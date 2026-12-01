/**
 *
 * (C) 2016 - 2021 KISTLER INSTRUMENTE AG, Winterthur, Switzerland
 * (C) 2016 - 2024 Stanislav Angelovic <stanislav.angelovic@protonmail.com>
 * (C) 2024 - 2025 Jason Monk <monkopedia@gmail.com>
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
package com.monkopedia.sdbus

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.serializersModuleOf
import kotlinx.serialization.serializer

/**
 * Wraps a value of any D-Bus-serializable type into a [Variant].
 *
 * The serializer and signature are deduced automatically from the reified type [T].
 *
 * @param value The value to wrap
 * @return A [Variant] holding [value]
 */
inline fun <reified T : Any> Variant(value: T): Variant {
    val serializer = serializer<T>()
    return Variant(serializer, serializersModuleOf<T>(serializer), value)
}

/**
 * Tests whether the value currently held by this [Variant] has the D-Bus signature of type [T].
 *
 * @return `true` if the contained value's signature matches the signature deduced from [T]
 */
inline fun <reified T> Variant.containsValueOfType(): Boolean {
    val signature = signatureOf<T>()
    return signature.value == peekValueType()
}

/**
 * Represents the D-Bus variant type, a self-describing container that can hold a value of any
 * other D-Bus type along with its signature.
 *
 * Construct a variant from a value with the [Variant] factory function, and read the value back
 * with [get]. Use [containsValueOfType] or [peekValueType] to inspect the contained type before
 * extracting it.
 *
 * A variant is safe to read from several threads at once.
 */
@Serializable(Variant.Companion::class)
class Variant constructor() {
    private val msg: PlainMessage = createPlainMessage()

    // Every read moves the cursor of `msg`, so concurrent readers of one variant would race on it
    // (#294): sd-bus corrupts the heap, and the JVM backend fails the read and can leave the
    // variant unreadable. ObjectManagerProxy hands the same variants to every collector, so every
    // use of `msg` holds this lock. It is per variant, and nothing called under it takes a
    // connection's lock (the only sd-bus wrapper reached is the pseudo connection's message
    // allocation, for a nested variant), so it cannot invert with a handler that already holds one.
    private val lock = SynchronizedObject()

    /**
     * Constructs a variant by serializing [value] using the given [strategy] and [module].
     *
     * @param strategy Serialization strategy used to encode [value]
     * @param module Serializers module providing any contextual serializers needed
     * @param value The value to wrap in the variant
     */
    constructor(
        strategy: SerializationStrategy<*>,
        module: SerializersModule,
        value: Any
    ) : this() {
        msg.openVariant(strategy.descriptor.asSignature.value)
        @Suppress("UNCHECKED_CAST")
        msg.serialize(strategy as SerializationStrategy<Any>, module, value)
        msg.closeVariant()
        msg.seal()
    }

    /**
     * Extracts and deserializes the value held by this variant as type [T].
     *
     * The serializer and expected signature are deduced from the reified type [T]. The contained
     * value must match that type/signature.
     *
     * @return The deserialized value
     */
    inline fun <reified T : Any> get(): T {
        val serializer = serializer<T>()
        return get(
            serializer,
            serializersModuleOf(serializer),
            signatureOf<T>()
        )
    }

    @PublishedApi
    internal fun <T : Any> get(
        type: DeserializationStrategy<T>,
        module: SerializersModule,
        signature: TypeSignature
    ): T = synchronized(lock) {
        msg.rewind(false)

        msg.enterVariant(signature.value)
        val v: T = try {
            msg.deserialize(type, module)
        } catch (e: Throwable) {
            // Leave the variant readable after a failed extraction. Native's enter validates the
            // contained signature before entering, so a mismatched get never gets this far; the
            // JVM backend has already consumed the value by the time decoding rejects it, and
            // without this unwind the variant stays entered and every later get, peekValueType
            // and containsValueOfType on it fails. The exit is best-effort because it can itself
            // fail on a partially read container, and it must not replace the real error.
            runCatching { msg.exitVariant() }
            throw e
        }
        msg.exitVariant()
        v
    }

    /** Whether this variant holds no value. */
    val isEmpty: Boolean
        get() = synchronized(lock) { msg.isEmpty }

    /**
     * Serializes the value held by this variant into [msg].
     *
     * @param msg Destination message to append the variant's contents to
     * @throws [com.monkopedia.sdbus.SdbusException] if this variant is empty
     */
    fun serializeTo(msg: Message): Unit = synchronized(lock) {
        if (this.msg.isEmpty) {
            throw createError(-1, "Cannot serialize an empty variant")
        }
        this.msg.rewind(true)
        this.msg.copyTo(msg, true)
    }

    /**
     * Populates this variant by reading a variant value from [msg].
     *
     * @param msg Source message to read the variant's contents from
     */
    fun deserializeFrom(msg: Message): Unit = synchronized(lock) {
        msg.copyTo(this.msg, false)
        this.msg.seal()
        this.msg.rewind(false)
    }

    /**
     * Returns the D-Bus signature string of the value currently held by this variant, or `null`
     * if it holds no value or the type cannot be determined.
     */
    fun peekValueType(): String? = synchronized(lock) {
        // An empty variant's message was never sealed, and sd-bus refuses to rewind an unsealed
        // message, so answer before touching the cursor (#211).
        if (msg.isEmpty) return@synchronized null
        msg.rewind(false)
        msg.peekType().contents
    }

    override fun toString(): String = "Variant(${peekValueType()})"

    /** Serializer for [Variant]. Variants are only (de)serializable within the sdbus machinery. */
    companion object : KSerializer<Variant> {
        const val SERIAL_NAME = "sdbus.Variant"
        override val descriptor: SerialDescriptor = buildClassSerialDescriptor(SERIAL_NAME)

        override fun deserialize(decoder: Decoder): Variant {
            error("Not serializable outside sdbus")
        }

        override fun serialize(encoder: Encoder, value: Variant) =
            error("Not serializable outside sdbus")
    }
}

/**
 * Strong type representing the D-Bus object path
 */
@Serializable(ObjectPath.Companion::class)
@kotlin.jvm.JvmInline
value class ObjectPath(
    /** The raw object path string, e.g. `/com/example/Foo`. */
    val value: String
) {
    override fun toString(): String = value

    companion object : KSerializer<ObjectPath> {
        const val SERIAL_NAME = "sdbus.ObjectPath"
        override val descriptor: SerialDescriptor =
            PrimitiveSerialDescriptor(SERIAL_NAME, PrimitiveKind.STRING)

        override fun deserialize(decoder: Decoder): ObjectPath =
            decoder.decodeInline(descriptor).decodeString().let(::ObjectPath)

        override fun serialize(encoder: Encoder, value: ObjectPath) =
            encoder.encodeInline(descriptor).encodeString(value.value)
    }
}

/**
 * Strong type representing the D-Bus bus/service/connection name
 */
@Serializable(BusName.Companion::class)
@kotlin.jvm.JvmInline
value class BusName(
    /** The raw bus/service name string, e.g. `com.example.Service`. */
    val value: String
) {
    override fun toString(): String = value

    companion object : KSerializer<BusName> {
        override val descriptor: SerialDescriptor
            get() = PrimitiveSerialDescriptor("sdbus.BusName", PrimitiveKind.STRING)

        override fun deserialize(decoder: Decoder): BusName =
            decoder.decodeInline(descriptor).decodeString().let(::BusName)

        override fun serialize(encoder: Encoder, value: BusName) {
            encoder.encodeInline(descriptor).encodeString(value.value)
        }
    }
}

/** Alias for [BusName], used where a well-known service name is expected. */
typealias ServiceName = BusName

/**
 * Strong type representing the D-Bus interface name
 */
@Serializable(InterfaceName.Companion::class)
@kotlin.jvm.JvmInline
value class InterfaceName(
    /** The raw interface name string, e.g. `org.freedesktop.DBus.Properties`. */
    val value: String
) {
    override fun toString(): String = value

    companion object : KSerializer<InterfaceName> {
        override val descriptor: SerialDescriptor
            get() = PrimitiveSerialDescriptor("sdbus.InterfaceName", PrimitiveKind.STRING)

        override fun deserialize(decoder: Decoder): InterfaceName =
            decoder.decodeInline(descriptor).decodeString().let(::InterfaceName)

        override fun serialize(encoder: Encoder, value: InterfaceName) {
            encoder.encodeInline(descriptor).encodeString(value.value)
        }
    }
}

/**
 * Strong type representing the D-Bus member name
 */
@Serializable(MemberName.Companion::class)
@kotlin.jvm.JvmInline
value class MemberName(
    /** The raw member name string identifying a method, signal, or property. */
    val value: String
) {
    override fun toString(): String = value

    companion object : KSerializer<MemberName> {
        override val descriptor: SerialDescriptor
            get() = PrimitiveSerialDescriptor("sdbus.MemberName", PrimitiveKind.STRING)

        override fun deserialize(decoder: Decoder): MemberName =
            decoder.decodeInline(descriptor).decodeString().let(::MemberName)

        override fun serialize(encoder: Encoder, value: MemberName) {
            encoder.encodeInline(descriptor).encodeString(value.value)
        }
    }
}

/** Alias for [MemberName], used where a method name is expected. */
typealias MethodName = MemberName

/** Alias for [MemberName], used where a signal name is expected. */
typealias SignalName = MemberName

/** Alias for [MemberName], used where a property name is expected. */
typealias PropertyName = MemberName

/**
 * Strong type representing a D-Bus type signature string (e.g. `"a{sv}"`).
 */
@Serializable(Signature.Companion::class)
@kotlin.jvm.JvmInline
value class Signature(
    /** The raw D-Bus signature string. */
    val value: String
) {

    override fun toString(): String = value

    /** Returns a new signature with [other] appended to this signature's string. */
    operator fun plus(other: String): Signature = Signature(value + other)

    companion object : KSerializer<Signature> {
        const val SERIAL_NAME = "sdbus.Signature"
        override val descriptor: SerialDescriptor =
            PrimitiveSerialDescriptor(SERIAL_NAME, PrimitiveKind.STRING)

        override fun deserialize(decoder: Decoder): Signature =
            decoder.decodeInline(descriptor).decodeString().let(::Signature)

        override fun serialize(encoder: Encoder, value: Signature) =
            encoder.encodeInline(descriptor).encodeString(value.value)
    }
}

/**
 * UnixFd is a representation of file descriptor D-Bus type that owns
 * the underlying fd, provides access to it, and closes the fd when
 * the UnixFd is released.
 *
 * **Nothing closes the fd at scope exit.** Release is either explicit — [release], or a
 * `use { }` block, since [UnixFd] is a [Resource] — or it happens at some later, unpredictable
 * garbage collection, which both backends use only as a backstop (a `kotlin.native.ref.Cleaner`
 * on native, a `java.lang.ref.Cleaner` on JVM). Dropping the last reference to a `UnixFd` and
 * letting the variable fall out of scope therefore returns the descriptor at no defined time, so
 * code that acquires fds in a loop must release them deterministically or it can exhaust the
 * process fd table. (This paragraph corrects the class documentation published up to and
 * including 1.0.1, which said the fd is closed "when the UnixFd goes out of scope"; that was
 * never true of either backend.)
 *
 * UnixFd can be default constructed (owning invalid fd), or constructed from
 * an explicitly provided fd by either duplicating ([UnixFd] primary constructor)
 * or adopting that fd as-is ([UnixFd.adopt]).
 *
 * **Duplicating and closing are backend-dependent on JVM.** For any valid (non-negative) fd, the
 * native backend `dup(2)`s in the primary constructor — throwing if the syscall fails — and
 * `close(2)`s on release; a negative fd is passed through and never closed on either backend.
 * The JVM backend reaches the descriptor through junixsocket's *optional* native support; when
 * that support is absent (no native binary for the platform, or a consumer where the reflective
 * access it needs is denied, e.g. a JPMS-modular application) the primary constructor returns the
 * caller's fd **unchanged**, so the instance aliases the caller's descriptor instead of owning a
 * duplicate, and [release] then closes nothing. Both degradations are silent: no exception, no
 * log, and no public way to ask which mode is in effect. On JVM, consequently, do not assume the
 * fd you passed in is still exclusively yours after `UnixFd(fd)`, and do not treat a completed
 * `release()` as proof that a descriptor was closed.
 */
expect class UnixFd internal constructor(fd: Int, adoptFd: Unit) : Resource {

    constructor(fd: Int = -1)
    constructor(other: UnixFd)

    override fun release()

    companion object {
        val SERIAL_NAME: String

        /**
         * Adopts [fd] as-is, taking over its ownership without duplicating it.
         *
         * The returned [UnixFd] owns [fd] and will close it upon [release]
         * (or when the instance is garbage collected). The caller must not
         * close [fd] afterwards. Contrast with the primary `UnixFd(fd)`
         * constructor, which duplicates the descriptor and leaves the
         * caller's fd untouched.
         *
         * Both halves of that contrast are unconditional only on the native backend; on JVM the
         * duplication, and the close on release, depend on junixsocket's optional native support.
         * See the [UnixFd] class documentation.
         */
        fun adopt(fd: Int): UnixFd
    }
}
