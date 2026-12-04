package com.monkopedia.sdbus

import com.monkopedia.sdbus.internal.jvmdbus.JvmStaticDispatch
import com.monkopedia.sdbus.internal.jvmdbus.isUnboundedTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.modules.SerializersModule

private fun <T> requireJvmCredential(value: T?, name: String): T = value
    ?: throw createError(-1, "$name failed: sender credentials unavailable on JVM")

actual sealed class Message {
    internal data class JvmVariantPayload(val signature: String, val value: Any?)

    // Wire-shaped representation of a D-Bus struct value in the JVM payload model: the
    // declared struct signature (e.g. "(is)") plus its decomposed field values in order.
    // Produced by JvmValueEncoder (serializing @Serializable struct types) and by the
    // signature-aware wire demarshaller (receiving structs from a remote peer); consumed by
    // JvmValueDecoder. See JvmValueCodec.jvm.kt (issue #71).
    internal data class JvmStructPayload(val signature: String, val fields: List<Any?>)
    internal data class Metadata(
        val interfaceName: String? = null,
        val memberName: String? = null,
        val sender: String? = null,
        val path: String? = null,
        val destination: String? = null,
        val credsPid: Int? = null,
        val credsUid: UInt? = null,
        val credsEuid: UInt? = null,
        val credsGid: UInt? = null,
        val credsEgid: UInt? = null,
        val credsSupplementaryGids: List<UInt>? = null,
        val selinuxContext: String? = null,
        // False only on a reply that must not be consumed as a result: one carrying an error
        // (createErrorReply) or the placeholder handed to an async callback when no reply was
        // produced (WireDbusBackend.invalidReply). Deliberately separate from the public
        // isValid, which on both backends means "wraps a constructed message" (#256).
        val replyUsable: Boolean = true,
        val empty: Boolean = true
    )

    internal var metadata: Metadata = Metadata()
    internal val payload: MutableList<Any?> = mutableListOf()

    // Declared D-Bus signature of the outgoing body, accumulated from each arg's
    // serializer descriptor as it is serialized. This is authoritative for the wire
    // signature: value-based inference cannot recover the element types of an empty
    // collection (an empty Map<String, Variant> has no entry to infer "a{sv}" from, so
    // inference yields the malformed "a{}", which makes the bus drop the connection).
    internal val declaredBodySignature: StringBuilder = StringBuilder()
    private var readIndex: Int = 0
    private var openVariantFrame: Pair<Int, String>? = null
    private val enteredVariantValues: ArrayDeque<Any?> = ArrayDeque()

    private fun nextValue(operation: String): Any? {
        if (readIndex >= payload.size) {
            throw createError(-1, "$operation failed: no remaining payload")
        }
        return payload[readIndex++]
    }
    internal fun nextRawValue(operation: String): Any? = nextValue(operation)
    internal fun nextDeserializedValue(operation: String): Any? =
        if (enteredVariantValues.isNotEmpty()) {
            enteredVariantValues.first()
        } else {
            nextRawValue(operation)
        }

    // Non-consuming view of the values nextDeserializedValue would produce, used to decide
    // between the structured (struct/grouped) and legacy value paths before reading anything.
    internal fun peekDeserializableValues(): List<Any?> = if (enteredVariantValues.isNotEmpty()) {
        listOf(enteredVariantValues.first())
    } else {
        payload.subList(readIndex, payload.size).toList()
    }

    internal actual fun append(item: Boolean): Unit = run { payload.add(item) }
    internal actual fun append(item: Short): Unit = run { payload.add(item) }
    internal actual fun append(item: Int): Unit = run { payload.add(item) }
    internal actual fun append(item: Long): Unit = run { payload.add(item) }
    internal actual fun append(item: UByte): Unit = run { payload.add(item) }
    internal actual fun append(item: UShort): Unit = run { payload.add(item) }
    internal actual fun append(item: UInt): Unit = run { payload.add(item) }
    internal actual fun append(item: ULong): Unit = run { payload.add(item) }
    internal actual fun append(item: Double): Unit = run { payload.add(item) }
    internal actual fun append(item: String): Unit = run { payload.add(item) }
    internal actual fun appendObjectPath(item: String): Unit = run { payload.add(item) }
    internal actual fun append(item: ObjectPath): Unit = run { payload.add(item.value) }
    internal actual fun append(item: Signature): Unit = run { payload.add(item.value) }
    internal actual fun appendSignature(item: String): Unit = run { payload.add(item) }
    internal actual fun append(item: UnixFd): Unit = run { payload.add(item.fd) }
    internal actual fun readBoolean(): Boolean {
        val value = nextValue("Message.readBoolean")
        return when (value) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            else -> throw createError(-1, "Message.readBoolean failed: unexpected payload type")
        }
    }
    internal actual fun readShort(): Short = (nextValue("Message.readShort") as Number).toShort()
    internal actual fun readInt(): Int = (nextValue("Message.readInt") as Number).toInt()
    internal actual fun readLong(): Long = (nextValue("Message.readLong") as Number).toLong()
    internal actual fun readUByte(): UByte =
        (nextValue("Message.readUByte") as Number).toByte().toUByte()
    internal actual fun readUShort(): UShort =
        (nextValue("Message.readUShort") as Number).toShort().toUShort()
    internal actual fun readUInt(): UInt =
        (nextValue("Message.readUInt") as Number).toInt().toUInt()
    internal actual fun readULong(): ULong =
        (nextValue("Message.readULong") as Number).toLong().toULong()
    internal actual fun readDouble(): Double =
        (nextValue("Message.readDouble") as Number).toDouble()
    internal actual fun readString(): String = nextValue("Message.readString").toString()
    internal actual fun readObjectPath(): ObjectPath =
        ObjectPath(nextValue("Message.readObjectPath").toString())
    internal actual fun readSignature(): Signature =
        Signature(nextValue("Message.readSignature").toString())
    internal actual fun readUnixFd(): UnixFd =
        UnixFd((nextValue("Message.readUnixFd") as Number).toInt())
    internal actual fun readVariant(): Variant {
        val value = nextValue("Message.readVariant")
        return value as? Variant
            ?: throw createError(-1, "Message.readVariant failed: unsupported payload type")
    }
    internal actual fun openContainer(signature: String): Unit = Unit
    internal actual fun closeContainer(): Unit = Unit
    internal actual fun openDictEntry(signature: String): Unit = Unit
    internal actual fun closeDictEntry(): Unit = Unit
    internal actual fun openVariant(signature: String): Unit = run {
        check(openVariantFrame == null) { "Nested JVM variant frames are not supported" }
        openVariantFrame = payload.size to signature
    }
    internal actual fun closeVariant(): Unit = run {
        val (startIndex, signature) = openVariantFrame
            ?: throw createError(-1, "Message.closeVariant failed: no open variant")
        val value = payload.getOrNull(startIndex)
            ?: throw createError(-1, "Message.closeVariant failed: missing variant payload")
        payload.subList(startIndex, payload.size).clear()
        payload.add(JvmVariantPayload(signature, value))
        openVariantFrame = null
    }
    internal actual fun openStruct(signature: String): Unit = Unit
    internal actual fun closeStruct(): Unit = Unit
    internal actual fun enterContainer(signature: String): Unit = Unit
    internal actual fun exitContainer(): Unit = Unit
    internal actual fun enterDictEntry(signature: String): Unit = Unit
    internal actual fun exitDictEntry(): Unit = Unit
    internal actual fun enterVariant(signature: String): Unit = run {
        val value = nextValue("Message.enterVariant")
        val variant = value as? JvmVariantPayload
            ?: throw createError(-1, "Message.enterVariant failed: unsupported payload type")
        enteredVariantValues.addFirst(variant.value)
    }
    internal actual fun exitVariant(): Unit = run {
        if (enteredVariantValues.isEmpty()) {
            throw createError(-1, "Message.exitVariant failed: no entered variant")
        }
        enteredVariantValues.removeFirst()
    }
    internal actual fun enterStruct(signature: String): Unit = Unit
    internal actual fun exitStruct(): Unit = Unit
    internal actual operator fun invoke(): Boolean = false
    internal actual fun clearFlags(): Unit = Unit

    actual val interfaceName: InterfaceName?
        get() = metadata.interfaceName?.let(::InterfaceName)
    actual val memberName: MemberName?
        get() = metadata.memberName?.let(::MemberName)
    actual val sender: BusName?
        get() = metadata.sender?.let(::BusName)
    actual val objectPath: ObjectPath?
        get() = metadata.path?.let(::ObjectPath)
    actual val destination: BusName?
        get() = metadata.destination?.let(::BusName)
    actual fun peekType(): PeekedType {
        val next = payload.getOrNull(readIndex) ?: return PeekedType(null, null)
        val signature = inferSignature(next) ?: return PeekedType(null, null)
        return PeekedType(signature.first(), signature.drop(1).ifEmpty { null })
    }

    // Native's isValid is `msg != null`, true for every message the library hands out. A JVM
    // Message always wraps its own payload, so it is likewise always true (#256).
    actual val isValid: Boolean
        get() = true
    actual val isEmpty: Boolean
        get() = payload.isEmpty()

    // The only container this payload model keeps open is an entered variant: arrays, structs and
    // dict entries are flattened, so their enter/exit calls are no-ops. `complete` is therefore
    // honoured against the variant stack, which is the whole of "any open containers" here.
    actual fun isAtEnd(complete: Boolean): Boolean =
        readIndex >= payload.size && (!complete || enteredVariantValues.isEmpty())
    actual fun copyTo(destination: Message, complete: Boolean) {
        // sd_bus_message_copy semantics: copy from the read cursor, consuming what is copied --
        // one complete value when `complete` is false, everything left when it is true -- and move
        // body data only, never the destination's header.
        if (readIndex >= payload.size) return
        val end = if (complete) payload.size else readIndex + 1
        val values = payload.subList(readIndex, end).toList()
        readIndex = end
        destination.payload.addAll(values)
    }
    actual fun seal(): Unit = Unit
    actual fun rewind(complete: Boolean): Unit = run {
        if (complete) {
            readIndex = 0
            enteredVariantValues.clear()
        } else if (enteredVariantValues.isEmpty()) {
            readIndex = 0
        }
        // Inside an entered variant the cursor always addresses that variant's single value, so
        // rewinding the currently open container has nothing to move -- and must not disturb the
        // outer cursor or pop the container, which is what sd_bus_message_rewind(m, false) does.
    }
    actual val credsPid: Int
        get() = requireJvmCredential(metadata.credsPid, "Message.credsPid")
    actual val credsUid: UInt
        get() = requireJvmCredential(metadata.credsUid, "Message.credsUid")
    actual val credsEuid: UInt
        get() = requireJvmCredential(metadata.credsEuid, "Message.credsEuid")
    actual val credsGid: UInt
        get() = requireJvmCredential(metadata.credsGid, "Message.credsGid")
    actual val credsEgid: UInt
        get() = requireJvmCredential(metadata.credsEgid, "Message.credsEgid")
    actual val credsSupplementaryGids: List<UInt>
        get() = requireJvmCredential(
            metadata.credsSupplementaryGids,
            "Message.credsSupplementaryGids"
        )
    actual val seLinuxContext: String
        get() = requireJvmCredential(
            metadata.selinuxContext,
            "Message.seLinuxContext"
        )
}

internal fun inferJvmPayloadSignature(value: Any?): String? = inferSignature(value)

private fun inferSignature(value: Any?): String? = when (value) {
    null -> null
    is Message.JvmVariantPayload -> "v${value.signature}"
    is Message.JvmStructPayload -> value.signature
    is Variant -> value.peekValueType()?.let { "v$it" }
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
    is List<*> -> {
        val elementSig = value.firstNotNullOfOrNull(::inferSignature) ?: return "a"
        "a$elementSig"
    }

    is Array<*> -> {
        val elementSig = value.firstNotNullOfOrNull(::inferSignature) ?: return "a"
        "a$elementSig"
    }

    is Map<*, *> -> {
        val first = value.entries.firstOrNull() ?: return "a{}"
        val keySig = inferSignature(first.key) ?: return "a{}"
        val valueSig = inferSignature(first.value) ?: return "a{}"
        "a{$keySig$valueSig}"
    }

    else -> null
}

private fun isSignatureCompatible(expected: String, actual: String): Boolean {
    if (expected == actual) return true
    // Containers are compared by their top-level type class only: value-based inference
    // cannot reliably reconstruct nested signatures (an empty list infers as just "a", an
    // empty dict as "a{}", and dict/variant element types come from the first runtime
    // value), so element types are deliberately not enforced here.
    return when (expected.firstOrNull()) {
        'v' -> actual.startsWith("v")
        'a' -> actual.startsWith("a")
        '(' -> actual.startsWith("(")
        else -> false
    }
}

private fun shouldEnforceSignature(expected: String): Boolean = when (expected.firstOrNull()) {
    'b',
    'y',
    'n',
    'q',
    'i',
    'u',
    'x',
    't',
    'd',
    's',
    'o',
    'g',
    'h',
    'a',
    '(',
    'v' -> true

    else -> false
}

private fun coerceForDescriptor(value: Any?, descriptor: SerialDescriptor): Any? {
    val wrapped = when (descriptor.serialName) {
        ObjectPath.SERIAL_NAME -> when (value) {
            is ObjectPath -> value
            is String -> ObjectPath(value)
            else -> value
        }

        "sdbus.BusName" -> when (value) {
            is BusName -> value
            is String -> BusName(value)
            else -> value
        }

        "sdbus.InterfaceName" -> when (value) {
            is InterfaceName -> value
            is String -> InterfaceName(value)
            else -> value
        }

        "sdbus.MemberName" -> when (value) {
            is MemberName -> value
            is String -> MemberName(value)
            else -> value
        }

        Signature.SERIAL_NAME -> when (value) {
            is Signature -> value
            is String -> Signature(value)
            else -> value
        }

        UnixFd.SERIAL_NAME -> when (value) {
            is UnixFd -> UnixFd(value.fd)
            is Number -> UnixFd(value.toInt())
            else -> value
        }

        // D-Bus y/q/u/t map to Kotlin's unsigned inline classes. The wire demarshaller may hand
        // back the signed primitive (e.g. a `ay` byte array arrives as java.lang.Byte values), so
        // box it into the expected unsigned type — otherwise a List<UByte> ends up holding Byte
        // and unboxing throws ClassCastException (e.g. reading a GATT characteristic value).
        "kotlin.UByte" -> when (value) {
            is UByte -> value
            is Number -> value.toByte().toUByte()
            else -> value
        }

        "kotlin.UShort" -> when (value) {
            is UShort -> value
            is Number -> value.toShort().toUShort()
            else -> value
        }

        "kotlin.UInt" -> when (value) {
            is UInt -> value
            is Number -> value.toInt().toUInt()
            else -> value
        }

        "kotlin.ULong" -> when (value) {
            is ULong -> value
            is Number -> value.toLong().toULong()
            else -> value
        }

        else -> value
    }
    if (wrapped !== value) return wrapped

    return when (descriptor.kind) {
        StructureKind.LIST -> {
            val expectsArray = descriptor.serialName == "kotlin.Array"
            if (expectsArray) {
                return when (value) {
                    is Array<*> -> value
                    else -> value
                }
            }
            val itemDescriptor = descriptor.getElementDescriptor(0)
            when (value) {
                is List<*> -> value.map { coerceForDescriptor(it, itemDescriptor) }
                is Array<*> -> value.map { coerceForDescriptor(it, itemDescriptor) }
                else -> value
            }
        }

        StructureKind.MAP -> {
            if (value !is Map<*, *>) return value
            val keyDescriptor = descriptor.getElementDescriptor(0)
            val valueDescriptor = descriptor.getElementDescriptor(1)
            value.entries.associate { (key, entryValue) ->
                coerceForDescriptor(key, keyDescriptor) to
                    coerceForDescriptor(entryValue, valueDescriptor)
            }
        }

        else -> value
    }
}

actual class MethodCall internal constructor() : Message() {
    internal var sentReply: MethodReply? = null
    private val replySent = CountDownLatch(1)

    actual fun send(timeout: Duration): MethodReply = send(timeout.inWholeMicroseconds.toULong())

    internal fun send(timeout: ULong): MethodReply {
        val interfaceName = metadata.interfaceName
            ?: throw createError(-1, "MethodCall.send failed: missing interface name")
        val methodName = metadata.memberName
            ?: throw createError(-1, "MethodCall.send failed: missing method name")
        val path = metadata.path
            ?: throw createError(-1, "MethodCall.send failed: missing object path")
        val invoke: () -> Any? = {
            JvmStaticDispatch.invokeOrNull(
                objectPath = path,
                interfaceName = interfaceName,
                methodName = methodName,
                args = payload,
                destination = metadata.destination
            )
                ?: throw createError(
                    -1,
                    "MethodCall.send failed: no static binding for $path:$interfaceName.$methodName/${payload.size}"
                )
        }
        // No deadline → run inline; a thread per call only pays off when a finite timeout must be
        // enforced. #233.
        val result = if (timeout == 0uL || isUnboundedTimeout(timeout)) {
            invoke()
        } else {
            val value = AtomicReference<Any?>()
            val failure = AtomicReference<Throwable?>()
            val done = CountDownLatch(1)
            kotlin.concurrent.thread(
                start = true,
                isDaemon = true,
                name = "sdbus-jvm-send-timeout"
            ) {
                runCatching { invoke() }
                    .onSuccess { value.set(it) }
                    .onFailure { failure.set(it) }
                done.countDown()
            }
            val timeoutMillis = ((timeout + 999uL) / 1000uL).toLong().coerceAtLeast(1L)
            if (!done.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
                throw createError(-1, "Method call timed out")
            }
            failure.get()?.let { throw it }
            value.get()
        }
        val values = when (result) {
            null,
            Unit -> emptyList()
            is JvmStaticDispatch.DispatchResult -> {
                result.reply.error?.let { throw it }
                if (!result.reply.metadata.replyUsable) {
                    throw createError(-1, "MethodCall.send failed: invalid reply")
                }
                result.reply.payload.toList()
            }

            else -> listOf(result)
        }
        return methodReplyFrom(
            Metadata(
                interfaceName = interfaceName,
                memberName = methodName,
                sender = metadata.destination,
                path = path,
                destination = metadata.sender,
                empty = values.isEmpty()
            ),
            values
        )
    }
    actual fun createReply(): MethodReply = MethodReply(this).also {
        it.metadata = Metadata(empty = true)
    }
    actual fun createErrorReply(error: SdbusException): MethodReply = MethodReply(this).also {
        it.error = error
        it.metadata = Metadata(replyUsable = false, empty = true)
    }
    actual var dontExpectReply: Boolean = false

    internal fun markReplySent(reply: MethodReply) {
        sentReply = reply
        replySent.countDown()
    }

    internal fun awaitReply(timeoutMillis: Long): MethodReply? {
        if (sentReply != null) return sentReply
        if (replySent.await(timeoutMillis, TimeUnit.MILLISECONDS)) return sentReply
        return null
    }
}

actual class MethodReply internal constructor(private val parentCall: MethodCall?) : Message() {
    internal constructor() : this(null)

    internal var error: SdbusException? = null

    actual fun send(): Unit = run {
        if (metadata.replyUsable) {
            metadata = metadata.copy(empty = payload.isEmpty())
        }
        parentCall?.markReplySent(this)
    }
}

actual class Signal internal constructor() : Message() {
    internal var sendAction: ((Signal) -> Unit)? = null

    actual fun setDestination(destination: BusName): Unit = run {
        metadata = metadata.copy(destination = destination.value)
    }

    actual fun send(): Unit = requireJvmCredential(
        sendAction,
        "Signal.send"
    )(this)
}

internal fun signalFromMetadata(
    metadata: Message.Metadata,
    sendAction: ((Signal) -> Unit)? = null
): Signal = Signal().also {
    it.metadata = metadata
    it.sendAction = sendAction
}

internal fun methodReplyFrom(metadata: Message.Metadata, payload: List<Any?>): MethodReply =
    MethodReply().also {
        it.metadata = metadata
        it.payload.addAll(payload)
    }

actual class PropertySetCall internal constructor() : Message()

actual class PropertyGetReply internal constructor() : Message()

actual class PlainMessage internal constructor() : Message()

actual fun createPlainMessage(): PlainMessage = PlainMessage()

@PublishedApi
internal actual fun <T> Message.serialize(
    serializer: SerializationStrategy<T>,
    module: SerializersModule,
    arg: T
) {
    val signature = runCatching { serializer.descriptor.asSignature.value }.getOrNull()
    if (signature != null && signature.contains('(')) {
        // Struct-containing types are decomposed into the wire-shaped value tree (structs
        // become JvmStructPayload) so the wire marshaller can marshal them (issue #71). A
        // degrouped serializer (multi-out reply, see DegroupingReturns.kt) produces one
        // top-level value per out-arg here, matching the wire shape of a grouped reply
        // (issue #74).
        val values = encodeToJvmValues(serializer, module, arg)
        payload.addAll(values)
        declaredBodySignature.append(
            if (values.size > 1) signature.removeSurrounding("(", ")") else signature
        )
        return
    }
    payload.add(arg)
    // Record the declared signature from the descriptor so the send path uses the
    // real type instead of inferring it from the (possibly empty) runtime value.
    signature?.let { declaredBodySignature.append(it) }
}

@PublishedApi
internal actual fun <T : Any> Message.deserialize(
    serializer: DeserializationStrategy<T>,
    module: SerializersModule
): T {
    if (serializer.descriptor.serialName == "kotlin.Unit") {
        @Suppress("UNCHECKED_CAST")
        return Unit as T
    }
    val declaredSig = runCatching { serializer.descriptor.asSignature.value }.getOrDefault("")
    if (declaredSig.contains('(')) {
        deserializeStructured(serializer, module, declaredSig)?.let { return it }
    }
    val value = nextDeserializedValue("Message.deserialize")
    val coerced = coerceForDescriptor(value, serializer.descriptor)
    val expectedSig = serializer.descriptor.asSignature.value
    val actualSig = inferSignature(coerced)
    if (
        actualSig != null &&
        shouldEnforceSignature(expectedSig) &&
        !isSignatureCompatible(expectedSig, actualSig)
    ) {
        // ENXIO: the native backend surfaces a signature mismatch as -ENXIO from
        // sd_bus_message_enter_container / read_basic, i.e. SdbusException("System.Error.ENXIO", ...).
        throw createError(
            6,
            "Message.deserialize failed: signature mismatch expected=$expectedSig actual=$actualSig"
        )
    }
    return coerced as? T
        ?: throw createError(
            -1,
            "Message.deserialize failed: unexpected payload type ${coerced?.let {
                it::class.simpleName
            }}"
        )
}

/**
 * Structured deserialization for types whose D-Bus signature contains a struct: rebuilds the
 * Kotlin value through its serializer from wire-shaped payload values (issue #71), including
 * grouped multi-out replies, which consume one payload value per out-arg through the common
 * degrouping machinery (issue #74). Returns `null` to fall through to the legacy value path
 * (raw in-process objects that were never decomposed, or containers without wire-shaped
 * struct values, which plain coercion already handles).
 */
private fun <T : Any> Message.deserializeStructured(
    serializer: DeserializationStrategy<T>,
    module: SerializersModule,
    expectedSig: String
): T? {
    val remaining = peekDeserializableValues()
    val first = remaining.firstOrNull()
        ?: return null // The legacy path produces the canonical "no remaining payload" error.
    if (expectedSig.first() == '(') {
        val firstSig = inferJvmPayloadSignature(first)
        if (first !is Message.JvmStructPayload && firstSig == null) {
            // A raw in-process Kotlin object passed through without decomposition; the
            // legacy cast path handles it.
            return null
        }
        val elementSigs = runCatching {
            serializer.descriptor.elementDescriptors.map { it.asSignature.value }
        }.getOrNull()
        // The payload is acceptable either as a single struct value or as the degrouped
        // tuple of a multi-out reply (one top-level value per out-arg). Which one applies
        // is decided by the serializer itself during decoding (a degrouped serializer
        // never enters the struct container); this check only enforces the same
        // strictness as the legacy path before any value is consumed.
        val singleOk = first is Message.JvmStructPayload &&
            isSignatureCompatible(expectedSig, firstSig!!)
        val groupedOk = elementSigs != null &&
            remaining.size >= elementSigs.size &&
            elementSigs.withIndex().all { (index, expected) ->
                val actual = inferJvmPayloadSignature(remaining[index])
                actual == null ||
                    !shouldEnforceSignature(expected) ||
                    isSignatureCompatible(expected, actual)
            }
        if (!singleOk && !groupedOk) {
            val actualSig = if (first is Message.JvmStructPayload) {
                firstSig
            } else {
                remaining.take(elementSigs?.size ?: 1)
                    .joinToString("") { inferJvmPayloadSignature(it) ?: "?" }
            }
            // ENXIO mirrors the native backend's sd_bus_message_enter_container failure.
            throw createError(
                6,
                "Message.deserialize failed: signature mismatch expected=$expectedSig actual=$actualSig"
            )
        }
    } else {
        // Container type holding struct values somewhere inside. Only the wire-shaped
        // representation needs structured decoding; raw pass-through values (and empty
        // containers) keep using the legacy coercion path.
        if (!containsJvmStructPayload(first)) return null
        val actualSig = inferJvmPayloadSignature(first)
        if (actualSig != null &&
            shouldEnforceSignature(expectedSig) &&
            !isSignatureCompatible(expectedSig, actualSig)
        ) {
            throw createError(
                6,
                "Message.deserialize failed: signature mismatch expected=$expectedSig actual=$actualSig"
            )
        }
    }
    return decodeFromJvmValues(serializer, module) { operation ->
        nextDeserializedValue(operation)
    }
}

internal actual fun <T> Message.deserializeArrayFast(
    signature: TypeSignature,
    items: MutableList<T>
) {
    @Suppress("UNCHECKED_CAST")
    val values = when (val value = nextRawValue("Message.deserializeArrayFast")) {
        is List<*> -> value
        is Array<*> -> value.toList()
        else -> throw createError(
            -1,
            "Message.deserializeArrayFast failed: expected array-like payload"
        )
    }
    items.addAll(values as List<T>)
}
