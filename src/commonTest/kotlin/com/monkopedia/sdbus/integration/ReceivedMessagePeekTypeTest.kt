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
package com.monkopedia.sdbus.integration

import com.monkopedia.sdbus.InterfaceName
import com.monkopedia.sdbus.Message
import com.monkopedia.sdbus.MethodCall
import com.monkopedia.sdbus.MethodName
import com.monkopedia.sdbus.MethodReply
import com.monkopedia.sdbus.ObjectPath
import com.monkopedia.sdbus.PropertyName
import com.monkopedia.sdbus.Proxy
import com.monkopedia.sdbus.ServiceName
import com.monkopedia.sdbus.SignalName
import com.monkopedia.sdbus.Variant
import com.monkopedia.sdbus.addVTable
import com.monkopedia.sdbus.createBusConnection
import com.monkopedia.sdbus.createObject
import com.monkopedia.sdbus.createProxy
import com.monkopedia.sdbus.deserialize
import com.monkopedia.sdbus.method
import com.monkopedia.sdbus.prop
import com.monkopedia.sdbus.serialize
import com.monkopedia.sdbus.signal
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable

/**
 * `Message.peekType()` on a message received over the bus, at every read position a caller can
 * reach: each top-level argument in turn after the ones before it have been read, a struct, a
 * variant and the value inside it, and the end of the body.
 *
 * The body is built from empty collections on purpose. They carry no element to infer a type
 * from, so only the wire signature can answer; the JVM backend used to infer from the decoded
 * value and report a bare `a` / `a{}` where native reports `as` / `a{sv}` (#320).
 */
class ReceivedMessagePeekTypeTest {

    @Serializable
    private data class StructWithList(val label: String, val items: List<String>)

    private data class FixtureIds(
        val service: ServiceName,
        val path: ObjectPath,
        val iface: InterfaceName
    )

    private fun uniqueFixtureIds(suffix: String): FixtureIds {
        val id = Random.nextInt(100_000, 999_999)
        val base = "com.monkopedia.sdbus.peek.$suffix$id"
        return FixtureIds(
            service = ServiceName(base),
            path = ObjectPath("/com/monkopedia/sdbus/peek/$suffix$id"),
            iface = InterfaceName("$base.Interface")
        )
    }

    private fun Message.peekString(): String = peekType().let { "${it.type}:${it.contents}" }

    // Peeks before each read of the mixed body the tests send.
    private fun Message.peekEveryPosition(): List<String> {
        rewind(false)
        val seen = mutableListOf<String>()
        seen += peekString()
        deserialize<List<String>>()
        seen += peekString()
        deserialize<Map<String, Variant>>()
        seen += peekString()
        deserialize<StructWithList>()
        seen += peekString()
        val variant = deserialize<Variant>()
        seen += "inner:${variant.peekValueType()}"
        seen += peekString()
        deserialize<List<Map<String, Variant>>>()
        seen += peekString()
        deserialize<Int>()
        seen += peekString()
        return seen
    }

    private val expectedPositions = listOf(
        "a:s",
        "a:{sv}",
        "r:sas",
        "v:a{sv}",
        "inner:a{sv}",
        "a:a{sv}",
        "i:null",
        "null:null"
    )

    private fun Message.appendMixedBody() {
        serialize(emptyList<String>())
        serialize(emptyMap<String, Variant>())
        serialize(StructWithList("x", emptyList()))
        serialize(Variant(emptyMap<String, Variant>()))
        serialize(emptyList<Map<String, Variant>>())
        serialize(7)
    }

    @Test
    fun receivedSignal_peeksTheWireSignatureAtEveryPosition() = runBlocking {
        val ids = uniqueFixtureIds("signal")
        val serverConnection = createBusConnection(ids.service)
        val proxyConnection = createBusConnection()
        val obj = createObject(serverConnection, ids.path)
        val signalName = SignalName("Mixed")
        val registration = obj.addVTable(ids.iface) {
            signal(signalName) { with<Int>("value") }
        }
        serverConnection.startEventLoop()
        proxyConnection.startEventLoop()
        val proxy = createProxy(proxyConnection, ids.service, ids.path)
        val observed = CompletableDeferred<List<String>>()
        val signalRegistration = proxy.registerSignalHandler(ids.iface, signalName) { message ->
            runCatching { message.peekEveryPosition() }
                .onSuccess { observed.complete(it) }
                .onFailure { observed.completeExceptionally(it) }
        }

        try {
            val signal = obj.createSignal(ids.iface, signalName)
            signal.appendMixedBody()
            obj.emitSignal(signal)
            assertEquals(expectedPositions, withTimeout(2_000) { observed.await() })
        } finally {
            signalRegistration.release()
            registration.release()
            proxy.release()
            obj.release()
            proxyConnection.stopEventLoop()
            serverConnection.stopEventLoop()
            proxyConnection.release()
            serverConnection.release()
        }
    }

    // Both ends of a method call: the server peeks the call it received, the client the reply,
    // through each way a raw call can be made. On JVM a same-process call skips the bus, so each
    // of these is a separate dispatch path that must carry the signature itself.
    @Test
    fun receivedMethodCallAndReply_viaProxyCallMethod_peekTheWireSignature() =
        withMethodFixture("viaProxy") { proxy, call -> proxy.callMethod(call) }

    // MethodCall.send with no deadline: on JVM the same-process dispatch runs inline.
    @Test
    fun receivedMethodCallAndReply_viaSendWithoutDeadline_peekTheWireSignature() =
        withMethodFixture("viaSendInf") { _, call -> call.send(Duration.INFINITE) }

    // MethodCall.send with a deadline: on JVM the dispatch runs on a watchdog thread.
    @Test
    fun receivedMethodCallAndReply_viaSendWithDeadline_peekTheWireSignature() =
        withMethodFixture("viaSendDeadline") { _, call -> call.send(5.seconds) }

    private fun withMethodFixture(suffix: String, invoke: (Proxy, MethodCall) -> MethodReply) {
        val ids = uniqueFixtureIds(suffix)
        val serverConnection = createBusConnection(ids.service)
        val proxyConnection = createBusConnection()
        val obj = createObject(serverConnection, ids.path)
        val registration = obj.addVTable(ids.iface) {
            method(MethodName("Inspect")) {
                call {
                        _: List<String>,
                        _: Map<String, Variant>,
                        _: StructWithList,
                        _: Variant,
                        _: List<Map<String, Variant>>,
                        _: Int
                    ->
                    obj.currentlyProcessedMessage.peekEveryPosition().joinToString(",")
                }
            }
            method(MethodName("EmptyDict")) {
                call<Map<String, Variant>> { emptyMap() }
            }
        }
        // A property on a second interface, so the object serves Properties at all; ids.iface
        // itself has none, so GetAll on it replies with an empty a{sv}.
        val propsRegistration = obj.addVTable(InterfaceName("${ids.iface.value}.Props")) {
            prop(PropertyName("Label")) { withGetter { "label" } }
        }
        serverConnection.startEventLoop()
        val proxy = createProxy(proxyConnection, ids.service, ids.path, runEventLoopThread = false)

        try {
            val call = proxy.createMethodCall(ids.iface, MethodName("Inspect"))
            call.appendMixedBody()
            val serverSaw = invoke(proxy, call).deserialize<String>()
            assertEquals(expectedPositions.joinToString(","), serverSaw, "server-side call")

            val reply = invoke(proxy, proxy.createMethodCall(ids.iface, MethodName("EmptyDict")))
            assertEquals("a:{sv}", reply.peekString(), "client-side reply")
            assertEquals(emptyMap(), reply.deserialize<Map<String, Variant>>())
            assertEquals("null:null", reply.peekString(), "client-side reply after the read")

            // A standard-interface reply: the backend serves GetAll itself, with no handler
            // declaring its signature.
            val getAll = proxy.createMethodCall(PROPERTIES_INTERFACE, MethodName("GetAll"))
            getAll.serialize(ids.iface.value)
            val properties = invoke(proxy, getAll)
            assertEquals("a:{sv}", properties.peekString(), "GetAll reply with no properties")
            assertEquals(emptyMap(), properties.deserialize<Map<String, Variant>>())
        } finally {
            runBlocking {
                proxyConnection.stopEventLoop()
                serverConnection.stopEventLoop()
            }
            propsRegistration.release()
            registration.release()
            proxy.release()
            obj.release()
            proxyConnection.release()
            serverConnection.release()
        }
    }

    private companion object {
        val PROPERTIES_INTERFACE = InterfaceName("org.freedesktop.DBus.Properties")
    }
}
