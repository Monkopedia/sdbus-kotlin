/**
 *
 * (C) 2024 - 2026 Jason Monk <monkopedia@gmail.com>
 *
 * Project: sdbus-kotlin
 * Description: High-level D-Bus IPC kotlin library based on sd-bus
 *
 * This file is part of sdbus-kotlin.
 *
 * sdbus-kotlin is free software: you can redistribute it and/or modify it under the terms of the
 * GNU Lesser General Public License as published by the Free Software Foundation, either
 * version 3 of the License, or (at your option) any later version.
 *
 * sdbus-kotlin is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License along with
 * sdbus-kotlin. If not, see <https://www.gnu.org/licenses/>.
 */
package com.monkopedia.sdbus.internal.jvmdbus

import com.monkopedia.sdbus.AsyncReplyHandler
import com.monkopedia.sdbus.BusName
import com.monkopedia.sdbus.Connection
import com.monkopedia.sdbus.InterfaceName
import com.monkopedia.sdbus.JvmConnection
import com.monkopedia.sdbus.MemberName
import com.monkopedia.sdbus.Message
import com.monkopedia.sdbus.MessageHandler
import com.monkopedia.sdbus.MethodCall
import com.monkopedia.sdbus.MethodName
import com.monkopedia.sdbus.MethodReply
import com.monkopedia.sdbus.ObjectPath
import com.monkopedia.sdbus.PendingAsyncCall
import com.monkopedia.sdbus.RequestNameReply
import com.monkopedia.sdbus.Resource
import com.monkopedia.sdbus.ServiceName
import com.monkopedia.sdbus.SignalHandler
import com.monkopedia.sdbus.SignalName
import com.monkopedia.sdbus.Signature
import com.monkopedia.sdbus.UnixFd
import com.monkopedia.sdbus.Variant
import com.monkopedia.sdbus.createError
import com.monkopedia.sdbus.createPlainMessage
import com.monkopedia.sdbus.methodReplyFrom
import com.monkopedia.sdbus.signalFromMetadata
import com.monkopedia.sdbus.splitTopLevelTypes
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.time.Duration

/**
 * The JVM D-Bus backend (epic #93): the one and only backend, routing everything through the
 * self-owned D-Bus connection ([DBusWireConnection]) — raw junixsocket transport, our own
 * marshaller and read/dispatch loop. dbus-java has been retired (phase 6).
 *
 * Scope, with a consistent same-process/cross-process split:
 * - method calls (sync + async) to a REMOTE peer and Properties Get/Set/GetAll go over the wire;
 *   a call to an object served by one of our OWN connections is dispatched in-process through the
 *   shared static-dispatch tables ([JvmStaticDispatch], [LocalObjectManagerRegistry], ...), exactly
 *   as the dbus-java backend short-circuits same-process calls;
 * - signal EMISSION goes OVER THE WIRE (phase 3b): an object served on the owned connection emits a
 *   real D-Bus SIGNAL via [emitWireSignal], so the bus routes it to every subscriber -- external
 *   processes AND same-JVM connections alike;
 * - signal RECEPTION is correspondingly wire-only: every subscriber (whether listening to an
 *   external peer or to one of our own objects) registers `AddMatch` + a reader filter via
 *   [installSignalMatch] over its own socket, so each signal is delivered exactly once. There is no
 *   in-process signal/match bus to fall back to: that was the dbus-java backend's same-process
 *   mechanism, and dbus-java is retired. Sender credentials ([withSenderCredentials]): on a
 *   BROKERED connection, a signal from one of our own connections is filled from the local
 *   process ([withLocalSenderCredentials]); on a brokerless DIRECT connection every incoming
 *   signal and method call carries the peer's socket credentials instead (#340);
 * - what stays DEFERRED is incoming method-call SERVING over the wire (phase 4).
 */
internal class WireDbusBackend : JvmDbusBackend {
    override fun createConnection(
        busType: JvmBusType,
        endpoint: String?,
        name: ServiceName?,
        fd: Int?
    ): JvmDbusConnection {
        if (fd != null || busType == JvmBusType.DIRECT_FD || busType == JvmBusType.SERVER_FD) {
            throw createError(-1, "JVM wire backend does not support fd-based connections")
        }
        val wire = runCatching {
            when (busType) {
                JvmBusType.DEFAULT, JvmBusType.SESSION -> DBusWireConnection.connectSession()
                JvmBusType.SYSTEM -> DBusWireConnection.connectSystem()
                JvmBusType.SESSION_ADDRESS -> endpoint?.let(DBusWireConnection::connect)
                // A DIRECT (brokerless) endpoint is peer-to-peer with no message-bus daemon: open
                // it in direct mode so the connection skips the org.freedesktop.DBus bootstrap
                // (Hello/RequestName/AddMatch) that an UnknownObject would otherwise fail on.
                JvmBusType.DIRECT_ADDRESS -> endpoint?.let(DBusWireConnection::connectDirect)
                JvmBusType.DIRECT_FD, JvmBusType.SERVER_FD -> null
            }
        }.getOrElse {
            throw createError(
                -1,
                "Failed to open bus${endpoint?.let { e -> " '$e'" }.orEmpty()}: ${it.message}"
            )
        }
            ?: throw createError(
                -1,
                "Failed to open bus: unsupported connection request for $busType"
            )
        return WireDbusConnection(wire).also { connection ->
            if (name != null) connection.requestName(name)
        }
    }

    override fun createProxy(
        connection: Connection,
        destination: ServiceName,
        objectPath: ObjectPath,
        runEventLoopThread: Boolean
    ): JvmDbusProxy {
        if (runEventLoopThread) connection.startEventLoop()
        val wireConnection = (connection as? JvmConnection)?.backend as? WireDbusConnection
        return WireDbusProxy(wireConnection, destination, objectPath)
    }

    override fun createObject(connection: Connection, objectPath: ObjectPath): JvmDbusObject {
        // Method dispatch and managed-object/property bookkeeping live in the shared in-process
        // registries; signal EMISSION goes OVER THE WIRE (epic #93 phase 3b): we hand WireDbusObject
        // a WireSignalEmitter bound to this connection's socket, so every signal it emits is a real
        // D-Bus SIGNAL the bus routes to all subscribers (external processes AND same-JVM
        // connections, each via its own AddMatch) -- uniform with the native backend, and the only
        // way a receiver can resolve our sender credentials off the bus.
        val wireConnection = (connection as? JvmConnection)?.backend as? WireDbusConnection
            ?: throw createError(-1, "createObject failed: connection has no wire transport")
        val wire = wireConnection.wireConnection
        val emitter =
            WireSignalEmitter { path, interfaceName, member, signature, payload, destination ->
                emitWireSignal(wire, path, interfaceName, member, signature, payload, destination)
            }
        return WireDbusObject(
            wireConnection,
            objectPath,
            runCatching { connection.uniqueName.value }.getOrNull(),
            emitter
        )
    }
}

/**
 * Marshals [payload] (converted from the high-level value model via [toWireBodyValue]) against
 * [signature] and sends it as a D-Bus SIGNAL on [wire]. The SENDER header is left unset: the bus
 * daemon stamps the authoritative sender (our unique name) and attaches our credentials. An
 * empty/blank signature means a no-argument signal (no body). When [destination] is non-null the
 * signal is unicast to that bus name (the daemon routes it to that peer alone, and the recipient
 * sees it as [Message.destination]); null leaves it a broadcast.
 */
private fun emitWireSignal(
    wire: DBusWireConnection,
    path: String,
    interfaceName: String,
    member: String,
    signature: String?,
    payload: List<Any?>,
    destination: String?
) {
    val effectiveSignature = signature?.takeUnless { it.isEmpty() }
    val body = if (effectiveSignature == null) emptyList() else payload.map(::toWireBodyValue)
    runCatching {
        wire.send(
            WireMessage(
                type = WireMessageType.SIGNAL,
                path = path,
                interfaceName = interfaceName,
                member = member,
                destination = destination?.takeUnless { it.isEmpty() },
                signature = effectiveSignature,
                body = body
            )
        )
    }.getOrElse {
        throw createError(-1, "emitSignal failed: ${it.message}")
    }
}

// A brokerless DIRECT connection is not told a unique name — there is no daemon to run Hello
// against — but the in-process registries (JvmStaticDispatch, WireServeRegistry,
// LocalObjectManagerRegistry, ...) are all keyed by it. Every such connection used to answer with
// the same constant ":jvm-wire", so two of them in one JVM shared one identity and objects they
// exported at the same path clobbered each other in the dispatch table. Give each its own name
// instead. #141.
private val directConnectionCounter = AtomicLong()

internal class WireDbusConnection(private val wire: DBusWireConnection) : JvmDbusConnection {
    private val localUniqueName: String =
        wire.uniqueName ?: ":jvm-wire-${directConnectionCounter.incrementAndGet()}"
    private val released = AtomicBoolean(false)
    private var timeout: Duration = Duration.ZERO

    val wireConnection: DBusWireConnection get() = wire
    fun isReleased(): Boolean = released.get()
    fun defaultTimeoutMicros(): ULong = timeout.inWholeMicroseconds.coerceAtLeast(0L).toULong()

    // Match the native backend (ConnectionImpl.checkNotReleased): every public connection op
    // rejects use after release() with the SAME IllegalArgumentException, instead of silently
    // succeeding (uniqueName / timeout) or throwing an unrelated closed-socket error. Parity #141.
    private fun checkNotReleased() =
        require(!released.get()) { "Connection has already been released" }

    init {
        LocalJvmServiceRegistry.registerLocalUniqueName(localUniqueName)
        // Serve incoming method calls (epic #93 phase 4 — closes #90): route every METHOD_CALL the
        // bus delivers to one of our exported objects through the shared dispatch tables and send
        // the reply. Runs on the connection's serve worker, never the reader thread.
        wire.setIncomingCallHandler { message ->
            WireServe.handleIncomingCall(wire, localUniqueName, message)
        }
    }

    override fun startEventLoop() = checkNotReleased()

    override suspend fun stopEventLoop() = checkNotReleased()

    override fun currentlyProcessedMessage(): Message {
        checkNotReleased()
        return JvmCurrentMessageContext.current() ?: createPlainMessage()
    }

    override fun setMethodCallTimeout(timeout: Duration): Unit = run {
        checkNotReleased()
        this.timeout = timeout
    }

    override fun getMethodCallTimeout(): Duration {
        checkNotReleased()
        return timeout
    }

    override fun addObjectManager(objectPath: ObjectPath): Resource {
        checkNotReleased()
        return LocalObjectManagerRegistry.register(objectPath.value, localUniqueName)
    }

    override fun uniqueName(): BusName {
        checkNotReleased()
        return BusName(localUniqueName)
    }

    override fun requestName(name: ServiceName, flags: UInt): RequestNameReply {
        checkNotReleased()
        val result = runCatching { wire.requestName(name.value, flags) }.getOrElse {
            throw createError(-1, "requestName failed: ${it.message}")
        }
        val reply = RequestNameReply.fromCode(result) ?: throw createError(
            -1,
            "requestName failed: RequestName returned $result for ${name.value}"
        )
        // Only register the well-known alias when we actually own the name.
        if (reply == RequestNameReply.PRIMARY_OWNER || reply == RequestNameReply.ALREADY_OWNER) {
            LocalJvmServiceRegistry.addAlias(localUniqueName, name.value)
        }
        return reply
    }

    override fun releaseName(name: ServiceName) {
        checkNotReleased()
        runCatching { wire.releaseName(name.value) }.getOrElse {
            throw createError(-1, "releaseName failed: ${it.message}")
        }
        LocalJvmServiceRegistry.removeAlias(localUniqueName, name.value)
    }

    override fun addMatch(match: String, callback: MessageHandler): Resource {
        checkNotReleased()
        val spec = parseMatchSpec(match).withResolvedOwner(wire)
        return installSignalMatch(wire, match, spec, callback)
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        LocalJvmServiceRegistry.unregisterLocalUniqueName(localUniqueName)
        runCatching { wire.close() }
    }
}

internal class WireDbusProxy(
    private val connection: WireDbusConnection?,
    private val destination: ServiceName,
    private val objectPath: ObjectPath
) : JvmDbusProxy {
    private val wire: DBusWireConnection? get() = connection?.wireConnection

    // Signal handlers registered through this proxy, released together on release() (native parity).
    private val signalRegistrations = CopyOnWriteArrayList<Resource>()

    override fun currentlyProcessedMessage(): Message {
        // Native's ProxyImpl reads through to the connection, which rejects use after release()
        // (ConnectionImpl.checkNotReleased). Parity #141.
        require(connection?.isReleased() != true) { "Connection has already been released" }
        return JvmCurrentMessageContext.current() ?: signalFromMetadata(Message.Metadata())
    }

    override fun createMethodCall(
        interfaceName: InterfaceName,
        methodName: MethodName
    ): MethodCall = MethodCall().also {
        it.metadata = Message.Metadata(
            interfaceName = interfaceName.value,
            memberName = methodName.value,
            destination = destination.value,
            path = objectPath.value,
            empty = true
        )
        // What send() stamps as the sender its same-process handler sees (#324). A connection's
        // unique name never changes, so reading it once here is exact.
        it.callerUniqueName = connection?.takeUnless { c -> c.isReleased() }?.uniqueName()?.value
        // send(Duration.ZERO) means "use the connection default" (#184). Capture the connection,
        // not this proxy, and read the default at send time -- the same order callMethod(message)
        // resolves it in.
        val owningConnection = connection
        it.connectionDefaultTimeoutMicros = { owningConnection?.defaultTimeoutMicros() ?: 0uL }
    }

    override fun callMethod(message: MethodCall): MethodReply = callMethod(message, 0uL)

    override fun callMethod(message: MethodCall, timeout: ULong): MethodReply {
        // Native parity (issue #81): a call after the proxy's connection was released must throw,
        // never be serviced (e.g. via the in-process dispatch short-circuit). ConnectionImpl guards
        // every post-release op with require(!released) { "Connection has already been released" }.
        require(connection?.isReleased() != true) { "Connection has already been released" }
        val effectiveTimeout =
            if (timeout == 0uL) connection?.defaultTimeoutMicros() ?: 0uL else timeout
        val interfaceName = message.interfaceName?.value
            ?: throw createError(-1, "callMethod failed: missing interface name")
        val methodName = message.memberName?.value
            ?: throw createError(-1, "callMethod failed: missing method name")
        val path = message.objectPath?.value ?: objectPath.value

        // Same-process serving: a call to an object served by any connection in our own process is
        // dispatched in-process through the shared static-dispatch table (this is not wire serving;
        // it is the same local dispatch the dbus-java backend uses for same-process calls). The
        // dispatch key prefers the owning local unique name but falls back to the destination, so
        // wildcard ("") and single-candidate registrations resolve exactly as dbus-java's do.
        val localOwner = localDispatchOwnerOrNull()
        val dispatchDestination = localOwner ?: destination.value

        if (message.dontExpectReply) {
            // Fire-and-forget parity with native sd_bus_send(no-reply): deliver the call for its
            // side effects but never wait for or surface a reply, and never throw for a missing
            // target. Previously the JVM client ignored the flag and blocked ~30s on callBlocking
            // (and threw UnknownMethod for a missing member). #141.
            runCatching {
                val handled = JvmStaticDispatch.hasHandler(
                    path,
                    interfaceName,
                    methodName,
                    message.payload,
                    dispatchDestination
                )
                when {
                    handled -> callLocalDispatch(
                        message,
                        interfaceName,
                        methodName,
                        path,
                        dispatchDestination
                    )
                    localOwner == null ->
                        wire?.let { sendNoReply(it, interfaceName, methodName, path, message) }
                    // A same-process member that doesn't exist: a no-reply caller sees nothing.
                }
            }
            return emptyReply()
        }

        if (JvmStaticDispatch.hasHandler(
                path,
                interfaceName,
                methodName,
                message.payload,
                dispatchDestination
            )
        ) {
            // No deadline (0 = connection default of "none", or an unbounded timeout such as the
            // high-level invoker's Duration.INFINITE default) → dispatch on the calling thread.
            // A watchdog thread only earns its keep when there is a deadline to enforce; spawning
            // one per call to wait forever cost a thread and ~15x the latency of the inline path,
            // making the same-process fast path slower than a real wire round-trip. #233.
            return if (effectiveTimeout == 0uL || isUnboundedTimeout(effectiveTimeout)) {
                callLocalDispatch(message, interfaceName, methodName, path, dispatchDestination)
            } else {
                callLocalDispatchWithTimeout(
                    message,
                    interfaceName,
                    methodName,
                    path,
                    dispatchDestination,
                    effectiveTimeout
                )
            }
        }
        if (localOwner != null) {
            // Peer / Introspectable are served on the incoming-wire path (WireServe) but are not
            // registered in local dispatch. Route them over the wire so a same-process caller gets
            // the same answer native serves via sd-bus, instead of a spurious UnknownMethod. The
            // wire serve (phase 4) always replies, so this cannot hang. #141.
            if (interfaceName == WireServe.PEER_INTERFACE ||
                interfaceName == WireServe.INTROSPECTABLE_INTERFACE
            ) {
                val standardWire = wire
                    ?: throw createError(-1, "callMethod failed: connection has no wire transport")
                return callRemote(
                    standardWire,
                    interfaceName,
                    methodName,
                    path,
                    message,
                    effectiveTimeout
                )
            }
            // Otherwise the destination is one of our own connections but no user handler matched.
            // Distinguish a wrong-argument-COUNT call (the member exists at another arity → native
            // returns InvalidArgs) from a truly-missing member (→ UnknownMethod). #141.
            val memberExists =
                JvmStaticDispatch.hasMember(path, interfaceName, methodName, dispatchDestination)
            throw com.monkopedia.sdbus.SdbusException(
                if (memberExists) {
                    "org.freedesktop.DBus.Error.InvalidArgs"
                } else {
                    "org.freedesktop.DBus.Error.UnknownMethod"
                },
                "No handler for $path:$interfaceName.$methodName on local destination " +
                    destination.value
            )
        }

        val realWire = wire
            ?: throw createError(-1, "callMethod failed: connection has no wire transport")
        return callRemote(realWire, interfaceName, methodName, path, message, effectiveTimeout)
    }

    private fun localDispatchOwnerOrNull(): String? {
        val localUnique = connection?.uniqueName()?.value ?: return null
        val destName = destination.value
        if (destName == localUnique) return localUnique
        return LocalJvmServiceRegistry.resolveLocalUniqueName(destName)
    }

    // Honors a per-call timeout for in-process dispatch (which may block on an async vtable
    // handler): runs the dispatch on a daemon thread and fails with a timeout error if it does not
    // complete in time, mirroring the dbus-java backend's callWithTimeout.
    private fun callLocalDispatchWithTimeout(
        message: MethodCall,
        interfaceName: String,
        methodName: String,
        path: String,
        dispatchDestination: String,
        timeoutMicros: ULong
    ): MethodReply {
        val result = java.util.concurrent.atomic.AtomicReference<MethodReply?>()
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val done = java.util.concurrent.CountDownLatch(1)
        thread(start = true, isDaemon = true, name = "sdbus-jvm-wire-local-timeout") {
            runCatching {
                callLocalDispatch(message, interfaceName, methodName, path, dispatchDestination)
            }.onSuccess { result.set(it) }.onFailure { failure.set(it) }
            done.countDown()
        }
        if (!done.await(
                microsToMillis(timeoutMicros),
                java.util.concurrent.TimeUnit.MILLISECONDS
            )
        ) {
            throw com.monkopedia.sdbus.SdbusException(
                "org.freedesktop.DBus.Error.Timeout",
                "Method call timed out"
            )
        }
        failure.get()?.let { throw it }
        return result.get() ?: throw createError(-1, "callMethod failed: missing result")
    }

    private fun callLocalDispatch(
        message: MethodCall,
        interfaceName: String,
        methodName: String,
        path: String,
        dispatchDestination: String
    ): MethodReply {
        val inbound = message.sameProcessInbound(
            interfaceName = interfaceName,
            methodName = methodName,
            path = path,
            sender = connection?.uniqueName()?.value,
            destination = destination.value
        )
        val result = runCatching {
            JvmStaticDispatch.invokeOrNull(
                objectPath = path,
                interfaceName = interfaceName,
                methodName = methodName,
                args = message.payload,
                inbound = inbound,
                destination = dispatchDestination
            )
        }.getOrElse {
            throw createError(-1, "callMethod failed: ${it.message}")
        } ?: throw createError(
            -1,
            "callMethod failed: no static binding for $path:$interfaceName.$methodName"
        )
        val values = when (result) {
            Unit -> emptyList()
            is JvmStaticDispatch.DispatchResult -> {
                result.reply.error?.let { throw it }
                if (!result.reply.metadata.replyUsable) {
                    throw createError(-1, "callMethod failed: method returned an invalid reply")
                }
                result.reply.payload.toList()
            }
            else -> listOf(result)
        }
        val replySignature = JvmStaticDispatch.replySignatureOf(result, interfaceName, methodName)
        return methodReplyFrom(
            Message.Metadata(
                interfaceName = interfaceName,
                memberName = methodName,
                sender = destination.value,
                path = path,
                destination = connection?.uniqueName()?.value ?: destination.value,
                empty = values.isEmpty()
            ),
            values
        ).also { it.adoptWireBodySignature(replySignature) }
    }

    // A valid, empty reply for a fire-and-forget (dontExpectReply) call, which never surfaces a
    // real reply to the caller.
    private fun emptyReply(): MethodReply =
        methodReplyFrom(Message.Metadata(empty = true), emptyList())

    // Sends a METHOD_CALL over the wire with NO_REPLY_EXPECTED and does not wait for a reply
    // (native sd_bus_send parity).
    private fun sendNoReply(
        realWire: DBusWireConnection,
        interfaceName: String,
        methodName: String,
        path: String,
        message: MethodCall
    ) {
        val payload = message.payload.toList()
        val signature = wireBodySignature(payload, message.declaredBodySignature.toString())
        realWire.send(
            WireMessage(
                type = WireMessageType.METHOD_CALL,
                flags = WireMessageFlags.NO_REPLY_EXPECTED,
                destination = destination.value.ifEmpty { null },
                path = path,
                interfaceName = interfaceName,
                member = methodName,
                signature = signature,
                body = if (signature == null) emptyList() else payload.map(::toWireBodyValue)
            )
        )
    }

    private fun callRemote(
        realWire: DBusWireConnection,
        interfaceName: String,
        methodName: String,
        path: String,
        message: MethodCall,
        timeoutMicros: ULong
    ): MethodReply {
        val payload = message.payload.toList()
        val signature = wireBodySignature(payload, message.declaredBodySignature.toString())
        val request = WireMessage(
            type = WireMessageType.METHOD_CALL,
            destination = destination.value.ifEmpty { null },
            path = path,
            interfaceName = interfaceName,
            member = methodName,
            signature = signature,
            body = if (signature == null) emptyList() else payload.map(::toWireBodyValue)
        )
        val reply = try {
            if (timeoutMicros == 0uL) {
                realWire.callBlocking(request)
            } else {
                realWire.callBlocking(request, microsToMillis(timeoutMicros))
            }
        } catch (e: DBusCallException) {
            // Preserve the wire ERROR_NAME verbatim, like the native backend copies it straight
            // into sd_bus_error instead of squeezing it through the errno mapping (issue #72).
            throw com.monkopedia.sdbus.SdbusException(
                e.errorName ?: "org.freedesktop.DBus.Error.Failed",
                e.errorMessage.orEmpty()
            )
        } catch (e: IOException) {
            throw createError(-1, "callMethod failed: ${e.message}")
        }
        return methodReplyFrom(
            Message.Metadata(
                interfaceName = interfaceName,
                memberName = methodName,
                sender = reply.sender ?: destination.value,
                path = reply.path ?: path,
                destination = reply.destination,
                empty = reply.body.isEmpty()
            ),
            fromWireReplyValues(reply.body, reply.signature)
        ).also { it.adoptWireBodySignature(reply.signature) }
    }

    override fun callMethodAsync(
        message: MethodCall,
        asyncReplyCallback: AsyncReplyHandler
    ): PendingAsyncCall = callMethodAsync(message, asyncReplyCallback, 0u)

    override fun callMethodAsync(
        message: MethodCall,
        asyncReplyCallback: AsyncReplyHandler,
        timeout: ULong
    ): PendingAsyncCall {
        val cancelled = AtomicBoolean(false)
        val pending = AtomicBoolean(true)
        val interfaceName = message.interfaceName?.value.orEmpty()
        val methodName = message.memberName?.value.orEmpty()
        val path = message.objectPath?.value ?: objectPath.value
        thread(
            start = true,
            isDaemon = true,
            name = "sdbus-jvm-wire-call-$interfaceName.$methodName"
        ) {
            val outcome = runCatching {
                if (timeout == 0uL) callMethod(message) else callMethod(message, timeout)
            }
            pending.set(false)
            if (cancelled.get()) return@thread
            outcome.fold(
                onSuccess = { asyncReplyCallback(it, null) },
                onFailure = {
                    val error = it as? com.monkopedia.sdbus.SdbusException
                        ?: createError(-1, it.message ?: "JVM wire async call failed")
                    asyncReplyCallback(invalidReply(path, interfaceName, methodName), error)
                }
            )
        }
        return PendingAsyncCall(
            cancelAction = { cancelled.set(true) },
            isPendingAction = { pending.get() }
        )
    }

    override suspend fun callMethodAsync(message: MethodCall): MethodReply = callMethod(message)

    override suspend fun callMethodAsync(message: MethodCall, timeout: ULong): MethodReply =
        if (timeout == 0uL) callMethod(message) else callMethod(message, timeout)

    private fun invalidReply(path: String, interfaceName: String, methodName: String): MethodReply =
        methodReplyFrom(
            Message.Metadata(
                interfaceName = interfaceName,
                memberName = methodName,
                sender = destination.value,
                path = path,
                replyUsable = false,
                empty = true
            ),
            emptyList()
        )

    override fun registerSignalHandler(
        interfaceName: InterfaceName,
        signalName: SignalName,
        signalHandler: SignalHandler
    ): Resource {
        val realWire = wire ?: throw createError(
            -1,
            "registerSignalHandler failed: connection has no wire transport"
        )
        val owner = destination.value
            .takeIf { it.isNotEmpty() && !it.startsWith(":") }
            ?.let { realWire.getNameOwner(it) }
        val spec = MatchSpec(
            sender = destination.value.ifEmpty { null },
            path = objectPath.value,
            interfaceName = interfaceName.value,
            member = signalName.value,
            resolvedOwner = owner
        )
        val rule = buildMatchRule(spec)
        val registration = installSignalMatch(realWire, rule, spec) { message ->
            signalHandler(message as com.monkopedia.sdbus.Signal)
        }
        signalRegistrations.add(registration)
        // Parity with native ProxyImpl.release(): releasing the proxy tears down its signal
        // handlers. Wrap so an explicit release() also removes it from the proxy's set; both the
        // wrapper and the underlying resource are idempotent, so double-release is safe. #141.
        return com.monkopedia.sdbus.ActionResource {
            signalRegistrations.remove(registration)
            registration.release()
        }
    }

    override fun release() {
        signalRegistrations.forEach { runCatching { it.release() } }
        signalRegistrations.clear()
    }
}

/** A parsed signal match used to filter incoming SIGNAL messages on the connection. */
private data class MatchSpec(
    val sender: String? = null,
    val path: String? = null,
    val interfaceName: String? = null,
    val member: String? = null,
    val resolvedOwner: String? = null
)

// Resolve a well-known sender= to its current unique owner (like registerSignalHandler does), so
// matches() can compare it against the daemon-stamped unique sender on incoming frames — otherwise
// a match rule with a well-known sender drops every signal. #141.
private fun MatchSpec.withResolvedOwner(wire: DBusWireConnection): MatchSpec {
    val name = sender
    if (name.isNullOrEmpty() || name.startsWith(":")) return this
    return copy(resolvedOwner = runCatching { wire.getNameOwner(name) }.getOrNull())
}

private fun parseMatchSpec(match: String): MatchSpec {
    val values = mutableMapOf<String, String>()
    match.split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .forEach { token ->
            val parts = token.split("=", limit = 2)
            if (parts.size == 2) {
                values[parts[0].trim()] = parts[1].trim().trim('\'').trim('"')
            }
        }
    return MatchSpec(
        sender = values["sender"],
        path = values["path"],
        interfaceName = values["interface"],
        member = values["member"]
    )
}

private fun buildMatchRule(spec: MatchSpec): String = buildString {
    append("type='signal'")
    spec.sender?.let { append(",sender='$it'") }
    spec.path?.let { append(",path='$it'") }
    spec.interfaceName?.let { append(",interface='$it'") }
    spec.member?.let { append(",member='$it'") }
}

private fun WireMessage.matches(spec: MatchSpec): Boolean {
    if (spec.path != null && path != spec.path) return false
    if (spec.interfaceName != null && interfaceName != spec.interfaceName) return false
    if (spec.member != null && member != spec.member) return false
    if (spec.sender != null) {
        val senderOk = sender == spec.sender ||
            (spec.resolvedOwner != null && sender == spec.resolvedOwner)
        if (!senderOk) return false
    }
    return true
}

// Installs a signal subscription that receives ENTIRELY over the wire (epic #93 phase 3b):
// [rule] is registered on the bus via AddMatch and [spec] filters the incoming SIGNAL frames the
// reader delivers. Because the wire backend now emits signals over the wire too (see
// [emitWireSignal]), this single path covers BOTH cross-process senders (e.g. a dbusmock peer) and
// our OWN same-JVM served objects: each connection has its own socket + AddMatch, so the bus routes
// every matching signal to it exactly once. There is no in-process signal/match bus to fall back to
// (that was the dbus-java backend's same-process mechanism, and dbus-java is retired).
private fun installSignalMatch(
    wire: DBusWireConnection,
    rule: String,
    spec: MatchSpec,
    callback: MessageHandler
): Resource {
    runCatching { wire.addMatch(rule) }.getOrElse {
        throw createError(-1, "addMatch failed: ${it.message}")
    }
    val subscription = wire.onSignal { wireMessage ->
        if (!wireMessage.matches(spec)) return@onSignal
        val signal = signalFromMetadata(
            Message.Metadata(
                interfaceName = wireMessage.interfaceName,
                memberName = wireMessage.member,
                sender = wireMessage.sender,
                path = wireMessage.path,
                destination = wireMessage.destination,
                empty = wireMessage.body.isEmpty()
            ).withSenderCredentials(wire, wireMessage.sender)
        )
        signal.payload.addAll(fromWireReplyValues(wireMessage.body, wireMessage.signature))
        signal.adoptWireBodySignature(wireMessage.signature)
        JvmCurrentMessageContext.withMessage(signal) { callback(signal) }
    }
    val removed = AtomicBoolean(false)
    return com.monkopedia.sdbus.ActionResource {
        if (!removed.compareAndSet(false, true)) return@ActionResource
        runCatching { subscription.close() }
        runCatching { wire.removeMatch(rule) }
    }
}

// --- sender credentials (received signals) ---------------------------------------------------

internal data class WireSenderCredentials(
    val pid: Int?,
    val uid: UInt?,
    val euid: UInt?,
    val gid: UInt?,
    val egid: UInt?,
    val supplementaryGids: List<UInt>?,
    val selinuxContext: String?
)

// This process's ids, all read from /proc/self/status (issue #260). The JDK has no
// geteuid()/getegid() binding, and com.sun.security.auth.module.UnixSystem (a JDK-internal class
// in jdk.security.auth) answers only part of the question -- and not quite the part its names
// suggest: libjaas takes the gid from getpwuid_r(getuid())->pw_gid, the LOGIN gid of the passwd
// entry, not the running real gid. The kernel publishes every id on three lines: `Uid:` and
// `Gid:` each carry four columns -- real, effective, saved-set, filesystem -- and `Groups:` carries
// the supplementary set (the same list getgroups() returns), so one file answers them all.
//
// Degradation: answering an accessor with a different id is a plausible wrong answer rather than
// a failure (issue #247), so an id that cannot be read is null -- the field stays unset and its
// accessor throws, like every other unavailable credential -- and is never filled from another
// column or another source. A missing or unreadable file nulls all five; a missing or malformed
// line nulls only the ids that line carries.

/** Column [column] (0 = real, 1 = effective, 2 = saved-set, 3 = fs) of the `Uid:`/`Gid:` line. */
internal fun idFromProcStatus(status: String, prefix: String, column: Int): UInt? =
    status.lineSequence()
        .firstOrNull { it.startsWith(prefix) }
        ?.removePrefix(prefix)
        ?.split('\t', ' ')
        ?.filter(String::isNotEmpty)
        ?.getOrNull(column)
        ?.toUIntOrNull()

internal fun effectiveIdFromProcStatus(status: String, prefix: String): UInt? =
    idFromProcStatus(status, prefix, column = 1)

internal fun realIdFromProcStatus(status: String, prefix: String): UInt? =
    idFromProcStatus(status, prefix, column = 0)

// The `Groups:` line. An EMPTY line is a process with no supplementary groups and yields an empty
// list (a real answer, as getgroups() returning 0 is); a missing line, or any entry that is not an
// id, yields null rather than a partial list that would under-report membership.
internal fun supplementaryGidsFromProcStatus(status: String): List<UInt>? {
    val line = status.lineSequence().firstOrNull { it.startsWith("Groups:") } ?: return null
    val ids = line.removePrefix("Groups:").split('\t', ' ').filter(String::isNotEmpty)
    return ids.map { it.toUIntOrNull() ?: return null }
}

internal fun wireCredentialsFromProcStatus(
    pid: Int?,
    status: String?,
    selinuxContext: String?
): WireSenderCredentials = WireSenderCredentials(
    pid = pid,
    uid = status?.let { realIdFromProcStatus(it, "Uid:") },
    euid = status?.let { effectiveIdFromProcStatus(it, "Uid:") },
    gid = status?.let { realIdFromProcStatus(it, "Gid:") },
    egid = status?.let { effectiveIdFromProcStatus(it, "Gid:") },
    supplementaryGids = status?.let(::supplementaryGidsFromProcStatus),
    selinuxContext = selinuxContext
)

// Credentials of THIS process, used for senders that are one of our own connections (resolved via
// LocalJvmServiceRegistry) on a BROKERED connection. A signal that traversed the bus carries the
// authoritative sender (the bus stamps it), and for a same-process sender that is this very
// process -- so reporting the local process credentials is correct and matches the dbus-java
// backend's local short-circuit (resolveSenderCredentials -> localProcessCredentialsOrNull).
// Every id comes from
// /proc/self/status (see [wireCredentialsFromProcStatus]). Credentials of an EXTERNAL sender would
// require a GetConnectionCredentials bus call, which cannot run on the reader thread that delivers
// signals without deadlocking; no test needs it, so it is intentionally left out here.
internal fun readLocalProcessWireCredentials(): WireSenderCredentials {
    val pid = runCatching { ProcessHandle.current().pid().toInt() }.getOrNull()
    val procStatus = runCatching {
        java.nio.file.Files.readString(java.nio.file.Paths.get("/proc/self/status"))
    }.getOrNull()
    val selinuxContext = runCatching {
        java.nio.file.Files.readString(java.nio.file.Paths.get("/proc/self/attr/current"))
            .trim('\u0000', ' ')
            .ifEmpty { null }
    }.getOrNull()
    return wireCredentialsFromProcStatus(pid, procStatus, selinuxContext)
}

private val localProcessWireCredentials: WireSenderCredentials by lazy {
    readLocalProcessWireCredentials()
}

// SO_PEERCRED, as junixsocket's AFUNIXSocketCredentials reports it (-1 = not available), mapped to
// the fields it actually carries (#340). The kernel fills `struct ucred` from the peer's EFFECTIVE
// ids (cred_to_ucred copies cred->euid / cred->egid), and sd-bus files them the same way --
// ucred.uid as SD_BUS_CREDS_EUID, ucred.gid as SD_BUS_CREDS_EGID -- so here they are euid/egid.
// The real uid/gid, the supplementary groups and the SELinux label are not in SO_PEERCRED: they
// stay null, so their accessors throw, and are never filled from this process or the effective ids.
// Null when the socket reported nothing at all.
internal fun wireCredentialsFromPeerCred(pid: Long, uid: Long, gid: Long): WireSenderCredentials? {
    val creds = WireSenderCredentials(
        pid = pid.takeIf { it in 1..Int.MAX_VALUE }?.toInt(),
        uid = null,
        euid = uid.takeIf { it in 0..MAX_VALID_ID }?.toUInt(),
        gid = null,
        egid = gid.takeIf { it in 0..MAX_VALID_ID }?.toUInt(),
        supplementaryGids = null,
        selinuxContext = null
    )
    return creds.takeUnless { it.pid == null && it.euid == null && it.egid == null }
}

// (uid_t)-1 / (gid_t)-1 is the "no id" value, never a real one.
private const val MAX_VALID_ID = 0xFFFF_FFFEL

/**
 * Attaches the credentials of whoever sent an incoming message on [wire] (#340).
 *
 * On a brokerless DIRECT connection the socket has exactly one peer and it sent the message, so
 * the message carries that peer's kernel credentials ([DBusWireConnection.peerCredentials]) --
 * whatever [sender] claims, and never this process's. `sender` there is chosen by the peer, so a
 * name lookup on it proves nothing about who wrote the frame. If the socket reported no
 * credentials the message carries none. This mirrors native, where sd-bus takes direct-connection
 * credentials from the socket and never from a name.
 *
 * On a brokered connection the daemon stamps [sender], and the local-registry path
 * ([withLocalSenderCredentials]) is used unchanged.
 */
internal fun Message.Metadata.withSenderCredentials(
    wire: DBusWireConnection,
    sender: String?
): Message.Metadata = if (wire.direct) {
    withPeerCredentials(wire.peerCredentials)
} else {
    withLocalSenderCredentials(sender)
}

/** Attaches a direct connection's [peer] credentials, or nothing when there are none. */
internal fun Message.Metadata.withPeerCredentials(peer: WireSenderCredentials?): Message.Metadata =
    peer?.let(::withCredentials) ?: this

/**
 * Carries the sender credentials of [inbound] -- the call being dispatched -- onto the message a
 * served handler is given, which is rebuilt from it. Only a direct connection's incoming call has
 * any to carry (#340); on every other path both sides are empty and this changes nothing.
 */
internal fun Message.Metadata.withSenderCredentialsOf(inbound: Message?): Message.Metadata {
    val from = inbound?.metadata ?: return this
    return copy(
        credsPid = from.credsPid,
        credsUid = from.credsUid,
        credsEuid = from.credsEuid,
        credsGid = from.credsGid,
        credsEgid = from.credsEgid,
        credsSupplementaryGids = from.credsSupplementaryGids,
        selinuxContext = from.selinuxContext
    )
}

// [creds] is a parameter only so a test can drive this mapping with five distinct ids: on any real
// process the effective ids equal the real ones, so a test that took the ids from the lazy above
// could not tell the two apart and would pass with #247's substitution restored.
//
// BROKERED connections only (see [withSenderCredentials]): the daemon stamped [sender], so a name
// that resolves to one of our own connections really is this process. On a direct connection the
// peer picks [sender], and this lookup would hand our credentials to whatever name it claimed.
internal fun Message.Metadata.withLocalSenderCredentials(
    sender: String?,
    creds: WireSenderCredentials = localProcessWireCredentials
): Message.Metadata {
    val senderName = sender?.takeIf { it.isNotBlank() } ?: return this
    if (LocalJvmServiceRegistry.resolveLocalUniqueName(senderName) == null) return this
    return withCredentials(creds)
}

private fun Message.Metadata.withCredentials(creds: WireSenderCredentials): Message.Metadata {
    if (creds.pid == null &&
        creds.uid == null &&
        creds.euid == null &&
        creds.gid == null &&
        creds.egid == null &&
        creds.supplementaryGids == null &&
        creds.selinuxContext == null
    ) {
        return this
    }
    return copy(
        credsPid = creds.pid,
        credsUid = creds.uid,
        credsEuid = creds.euid,
        credsGid = creds.gid,
        credsEgid = creds.egid,
        credsSupplementaryGids = creds.supplementaryGids,
        selinuxContext = creds.selinuxContext
    )
}

// --- value-model <-> marshaller-model bridge -------------------------------------------------

/**
 * Whether [timeoutMicros] is effectively "wait forever": [kotlin.time.Duration.INFINITE] converts
 * to `Long.MAX_VALUE` microseconds (~292,000 years), so no deadline can ever fire and there is
 * nothing for a timeout watchdog to enforce.
 */
internal fun isUnboundedTimeout(timeoutMicros: ULong): Boolean =
    timeoutMicros >= Long.MAX_VALUE.toULong()

private fun microsToMillis(micros: ULong): Long =
    ((micros + 999uL) / 1000uL).toLong().coerceAtLeast(1L)

/**
 * Converts a value from the high-level sdbus payload model into the model [DBusMarshaller]
 * consumes. The two models already share their representation (Strings, unsigned boxes,
 * [Message.JvmStructPayload]/[Message.JvmVariantPayload], [ObjectPath]/[Signature]/[UnixFd],
 * List/Map); the only normalization needed is turning a high-level [Variant] into a
 * [Message.JvmVariantPayload], recursively. The marshaller's own coercion handles the rest
 * (e.g. [ObjectPath]/[Signature] as strings, [UnixFd] as its int). The reply path needs NO
 * conversion: the demarshaller already produces decoder-compatible values.
 */
internal fun toWireBodyValue(value: Any?): Any? = when (value) {
    is Variant -> variantToPayload(value)
    // The string-like strong-name value classes arrive boxed in the payload (e.g. the
    // InterfaceName/PropertyName args of a Properties.Get call), since serialize() adds the raw
    // arg for a non-struct descriptor. Unwrap them to their String so the marshaller's `s`
    // handling accepts them, mirroring the dbus-java path's toJavaSignalValue. (ObjectPath,
    // Signature and UnixFd pass through: the marshaller coerces those itself.)
    is BusName -> value.value
    is InterfaceName -> value.value
    // MemberName covers its PropertyName/SignalName/MethodName typealiases (e.g. GetAll's
    // PropertyName map keys), which must unwrap to their String for the marshaller's `s` handling.
    is MemberName -> value.value
    is Message.JvmVariantPayload ->
        Message.JvmVariantPayload(value.signature, toWireBodyValue(value.value))
    is Message.JvmStructPayload ->
        Message.JvmStructPayload(value.signature, value.fields.map(::toWireBodyValue))
    is Map<*, *> -> value.entries.associate { (k, v) -> toWireBodyValue(k) to toWireBodyValue(v) }
    is List<*> -> value.map(::toWireBodyValue)
    is Array<*> -> value.map(::toWireBodyValue)
    else -> value
}

private fun variantToPayload(variant: Variant): Message.JvmVariantPayload {
    val signature = variant.peekValueType()
        ?: throw createError(-1, "Cannot marshal an empty variant")
    val message = createPlainMessage()
    variant.serializeTo(message)
    message.rewind(false)
    message.enterVariant(signature)
    val value = message.nextDeserializedValue("variantToPayload")
    message.exitVariant()
    return Message.JvmVariantPayload(signature, toWireBodyValue(value))
}

// --- reply/signal value-model bridge (wire -> decoder) ---------------------------------------

/**
 * Converts the demarshaller's wire value model into the canonical decoder-compatible model the
 * high-level deserializer expects -- the SAME model the dbus-java reply path produces
 * ([com.monkopedia.sdbus.internal.jvmdbus] fromJavaWireValue): a wire variant
 * ([Message.JvmVariantPayload]) becomes a high-level [Variant] (the decoder reads variants as
 * [Variant], never as the raw payload box); an object-path/signature that demarshalled to a bare
 * String becomes its strong [ObjectPath]/[Signature] type, so signature inference and grouped
 * multi-out (`(vo)` etc.) detection see the right element type instead of "s"; structs/arrays/
 * dicts recurse. The reply SIGNATURE header field is authoritative -- it is the only way to know a
 * String is `o`/`g` or what an element/entry type is -- so it drives the conversion. Without this
 * the reply body is NOT decoder-compatible (variants ClassCastException, `o` trips signature
 * enforcement); the demarshaller alone is signature-agnostic about these distinctions.
 */
internal fun fromWireReplyValues(body: List<Any?>, signature: String?): List<Any?> {
    val types = signature?.let(::splitTopLevelTypes).orEmpty()
    return body.mapIndexed { index, value -> fromWireReplyValue(value, types.getOrNull(index)) }
}

private fun fromWireReplyValue(value: Any?, signature: String?): Any? = when (value) {
    is Message.JvmVariantPayload -> wireVariant(value)
    is Message.JvmStructPayload -> {
        val fieldTypes = splitTopLevelTypes(value.signature.removeSurrounding("(", ")"))
        Message.JvmStructPayload(
            value.signature,
            value.fields.mapIndexed { i, field ->
                fromWireReplyValue(field, fieldTypes.getOrNull(i))
            }
        )
    }

    is Map<*, *> -> {
        val (keyType, valueType) = dictEntryTypes(signature)
        value.entries.associate { (k, v) ->
            fromWireReplyValue(k, keyType) to fromWireReplyValue(v, valueType)
        }
    }

    is List<*> -> {
        val elementType = signature?.takeIf { it.startsWith("a") }?.substring(1)
        value.map { fromWireReplyValue(it, elementType) }
    }

    is String -> when (signature) {
        "o" -> ObjectPath(value)
        "g" -> Signature(value)
        else -> value
    }

    else -> value
}

/**
 * Wraps a demarshalled wire variant in a high-level [Variant], converting its inner value
 * recursively so a nested variant/object-path is itself decoder-compatible once the variant is
 * unwrapped via `get()`. Mirrors PureJavaDbusBackend.fromJavaVariantValue.
 */
private fun wireVariant(payload: Message.JvmVariantPayload): Variant {
    val message = createPlainMessage()
    message.payload.add(
        Message.JvmVariantPayload(
            payload.signature,
            fromWireReplyValue(payload.value, payload.signature)
        )
    )
    return Variant().apply { deserializeFrom(message) }
}

/** Key/value element types of a dict signature `a{kv}`, or (null, null) if not a dict. */
private fun dictEntryTypes(signature: String?): Pair<String?, String?> {
    if (signature == null || !signature.startsWith("a{") || !signature.endsWith("}")) {
        return null to null
    }
    val parts = splitTopLevelTypes(signature.substring(2, signature.length - 1))
    return parts.getOrNull(0) to parts.getOrNull(1)
}

/**
 * Wire signature for an outgoing body. Prefer the declared signature accumulated from serializer
 * descriptors (correct even for empty collections); fall back to value-based inference only when
 * no usable declared signature is available. Returns null for an empty body.
 */
private fun wireBodySignature(payload: List<Any?>, declaredSignature: String?): String? {
    if (payload.isEmpty()) return null
    if (!declaredSignature.isNullOrEmpty() &&
        countTopLevelTypes(declaredSignature) == payload.size
    ) {
        return declaredSignature
    }
    return payload.joinToString(separator = "") { value ->
        inferWireElementSignature(value)
            ?: throw createError(
                -1,
                "callMethod failed: unsupported argument type ${value?.let {
                    it::class.simpleName
                }}"
            )
    }
}

private fun inferWireElementSignature(value: Any?): String? = when (value) {
    null -> null
    is Message.JvmVariantPayload -> "v"
    is Message.JvmStructPayload -> value.signature
    is Variant -> "v"
    is Boolean -> "b"
    is Byte, is UByte -> "y"
    is Short -> "n"
    is UShort -> "q"
    is Int -> "i"
    is UInt -> "u"
    is Long -> "x"
    is ULong -> "t"
    is Float, is Double -> "d"
    is String -> "s"
    is ObjectPath -> "o"
    is Signature -> "g"
    is UnixFd -> "h"
    is List<*> -> "a" + (value.firstNotNullOfOrNull(::inferWireElementSignature) ?: return "a")
    is Array<*> -> "a" + (value.firstNotNullOfOrNull(::inferWireElementSignature) ?: return "a")
    is Map<*, *> -> {
        val first = value.entries.firstOrNull() ?: return "a{}"
        val keySig = inferWireElementSignature(first.key) ?: return "a{}"
        val valueSig = inferWireElementSignature(first.value) ?: return "a{}"
        "a{$keySig$valueSig}"
    }
    else -> null
}

/** Counts the number of top-level complete types in a signature (e.g. "sa{sv}" -> 2). */
private fun countTopLevelTypes(signature: String?): Int {
    if (signature.isNullOrEmpty()) return 0
    fun parseOne(index: Int): Int {
        if (index >= signature.length) return index
        return when (signature[index]) {
            'a' -> parseOne(index + 1)
            '(' -> {
                var i = index + 1
                while (i < signature.length && signature[i] != ')') i = parseOne(i)
                (i + 1).coerceAtMost(signature.length)
            }
            '{' -> {
                var i = index + 1
                while (i < signature.length && signature[i] != '}') i = parseOne(i)
                (i + 1).coerceAtMost(signature.length)
            }
            else -> index + 1
        }
    }
    var count = 0
    var index = 0
    while (index < signature.length) {
        val next = parseOne(index)
        if (next <= index) break
        count++
        index = next
    }
    return count
}
