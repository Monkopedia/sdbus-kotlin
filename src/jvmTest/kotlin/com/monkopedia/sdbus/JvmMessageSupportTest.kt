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
package com.monkopedia.sdbus

import com.monkopedia.sdbus.internal.jvmdbus.JvmStaticDispatch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class JvmMessageSupportTest {
    @Test
    fun methodCallSend_dispatchesViaStaticRegistry() {
        JvmStaticDispatch.register(
            objectPath = "/org/example/send",
            interfaceName = "org.example.Send",
            methodName = "Add",
            argCount = 2
        ) { args ->
            (args[0] as Int) + (args[1] as Int)
        }
        try {
            val call = MethodCall().also {
                it.metadata = Message.Metadata(
                    interfaceName = "org.example.Send",
                    memberName = "Add",
                    path = "/org/example/send",
                    empty = false
                )
            }
            call.append(20)
            call.append(22)

            val reply = call.send(Duration.ZERO)

            reply.rewind(false)
            assertEquals(42, reply.readInt())
        } finally {
            JvmStaticDispatch.unregister(
                objectPath = "/org/example/send",
                interfaceName = "org.example.Send",
                methodName = "Add",
                argCount = 2
            )
        }
    }

    @Test
    fun methodCallSend_honorsTimeout() {
        JvmStaticDispatch.register(
            objectPath = "/org/example/send",
            interfaceName = "org.example.Send",
            methodName = "SlowAdd",
            argCount = 2
        ) { args ->
            Thread.sleep(200)
            (args[0] as Int) + (args[1] as Int)
        }
        try {
            val call = MethodCall().also {
                it.metadata = Message.Metadata(
                    interfaceName = "org.example.Send",
                    memberName = "SlowAdd",
                    path = "/org/example/send",
                    empty = false
                )
            }
            call.append(20)
            call.append(22)

            val thrown = assertFailsWith<SdbusException> {
                call.send(1.milliseconds)
            }
            assertTrue(thrown.errorMessage.contains("timed out"))
        } finally {
            JvmStaticDispatch.unregister(
                objectPath = "/org/example/send",
                interfaceName = "org.example.Send",
                methodName = "SlowAdd",
                argCount = 2
            )
        }
    }

    // #256: isValid means "wraps a constructed message" on both backends, so an error reply reports
    // it too. Whether a reply may be consumed as a result is the separate, internal replyUsable.
    @Test
    fun replies_reportIsValid_whileOnlyAnErrorReplyIsUnusable() {
        val call = MethodCall()
        val ok = call.createReply()
        val failed = call.createErrorReply(createError(-1, "boom"))

        assertTrue(ok.isValid)
        assertTrue(failed.isValid, "an error reply still wraps a constructed message")
        assertTrue(ok.metadata.replyUsable)
        assertFalse(failed.metadata.replyUsable, "an error reply must stay unusable internally")
    }

    // #256: the "invalid reply" guards must key on replyUsable, not on the public isValid, or an
    // unusable reply without an attached error would be consumed as an empty result.
    @Test
    fun methodCallSend_rejectsAnUnusableDispatchReply() {
        JvmStaticDispatch.register(
            objectPath = "/org/example/send",
            interfaceName = "org.example.Send",
            methodName = "Unusable",
            argCount = 0
        ) {
            JvmStaticDispatch.DispatchResult(
                methodReplyFrom(Message.Metadata(replyUsable = false), emptyList())
            )
        }
        try {
            val call = MethodCall().also {
                it.metadata = Message.Metadata(
                    interfaceName = "org.example.Send",
                    memberName = "Unusable",
                    path = "/org/example/send"
                )
            }

            val thrown = assertFailsWith<SdbusException> { call.send(Duration.ZERO) }
            assertTrue(thrown.errorMessage.contains("invalid reply"), thrown.errorMessage)
        } finally {
            JvmStaticDispatch.unregister(
                objectPath = "/org/example/send",
                interfaceName = "org.example.Send",
                methodName = "Unusable",
                argCount = 0
            )
        }
    }

    @Test
    fun proxyCallMethod_rejectsAnUnusableLocalDispatchReply() {
        val service = ServiceName("org.example.jvm.unusable.reply")
        val path = ObjectPath("/org/example/jvm/unusable")
        val connection = createBusConnection()
        val proxy = createProxy(connection, service, path, runEventLoopThread = false)
        JvmStaticDispatch.register(
            objectPath = path.value,
            interfaceName = "org.example.Unusable",
            methodName = "Call",
            argCount = 0,
            destination = service.value
        ) {
            JvmStaticDispatch.DispatchResult(
                methodReplyFrom(Message.Metadata(replyUsable = false), emptyList())
            )
        }
        try {
            val call =
                proxy.createMethodCall(InterfaceName("org.example.Unusable"), MethodName("Call"))
            val thrown = assertFailsWith<SdbusException> { proxy.callMethod(call) }
            assertTrue(thrown.errorMessage.contains("invalid reply"), thrown.errorMessage)
        } finally {
            JvmStaticDispatch.unregister(
                objectPath = path.value,
                interfaceName = "org.example.Unusable",
                methodName = "Call",
                argCount = 0,
                destination = service.value
            )
            proxy.release()
            connection.release()
        }
    }

    @Test
    fun signalSend_emitsThroughBoundObjectEmitter() {
        val service = ServiceName("org.example.jvm.signal.send")
        val path = ObjectPath("/org/example/jvm/signal/send")
        val iface = InterfaceName("org.example.jvm.Signal")
        val signalName = SignalName("Changed")
        val serverConnection = createBusConnection(service)
        val proxyConnection = createBusConnection()
        val obj = createObject(serverConnection, path)
        val proxy = createProxy(proxyConnection, service, path, runEventLoopThread = false)
        val latch = CountDownLatch(1)
        val value = arrayOf<Int?>(null)
        val registration = proxy.registerSignalHandler(iface, signalName) { message ->
            message.rewind(false)
            value[0] = message.readInt()
            latch.countDown()
        }

        try {
            val signal = obj.createSignal(iface, signalName)
            signal.append(42)
            signal.send()

            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals(42, value[0])
        } finally {
            registration.release()
            proxy.release()
            obj.release()
            proxyConnection.release()
            serverConnection.release()
        }
    }

    @Test
    fun signalSend_withoutBoundEmitterFailsWithSdbusError() {
        val signal = Signal().also {
            it.metadata = Message.Metadata(
                interfaceName = "org.example.jvm.Signal",
                memberName = "Changed",
                path = "/org/example/jvm/signal",
                empty = true
            )
        }

        assertFailsWith<SdbusException> {
            signal.send()
        }
    }

    // #246: copyTo moves body data only. The destination's header is its identity, and native's
    // sd_bus_message_copy never touches it. Asserted here rather than in commonTest because the
    // common surface offers no way to build a header-bearing message without a bus.
    @Test
    fun copyTo_leavesTheDestinationHeaderAlone() {
        val source = createPlainMessage()
        source.append(42)
        source.seal()

        val destination = MethodCall().also {
            it.metadata = Message.Metadata(
                interfaceName = "org.example.Copy",
                memberName = "Target",
                path = "/org/example/copy",
                empty = true
            )
        }

        source.copyTo(destination, true)

        assertEquals(
            InterfaceName("org.example.Copy"),
            destination.interfaceName,
            "copyTo must copy contents, not identity: the destination keeps its own header"
        )
        assertEquals(MemberName("Target"), destination.memberName)
        assertEquals(ObjectPath("/org/example/copy"), destination.objectPath)
        assertEquals(42, destination.readInt())
    }

    @Test
    fun credentialAccessors_doNotUseUnsupportedOperationExceptions() {
        val message = createPlainMessage()

        val failures = listOf(
            runCatching { message.credsPid }.exceptionOrNull(),
            runCatching { message.credsUid }.exceptionOrNull(),
            runCatching { message.credsEuid }.exceptionOrNull(),
            runCatching { message.credsGid }.exceptionOrNull(),
            runCatching { message.credsEgid }.exceptionOrNull(),
            runCatching { message.credsSupplementaryGids }.exceptionOrNull(),
            runCatching { message.seLinuxContext }.exceptionOrNull()
        )

        failures.forEach { failure ->
            assertFalse(failure is UnsupportedOperationException)
        }
    }

    @Test
    fun credentialAccessors_withoutSenderCredentialsFailWithSdbusError() {
        val message = createPlainMessage()

        assertFailsWith<SdbusException> { message.credsPid }
        assertFailsWith<SdbusException> { message.credsUid }
        assertFailsWith<SdbusException> { message.credsEuid }
        assertFailsWith<SdbusException> { message.credsGid }
        assertFailsWith<SdbusException> { message.credsEgid }
        assertFailsWith<SdbusException> { message.credsSupplementaryGids }
        assertFailsWith<SdbusException> { message.seLinuxContext }
    }

    // Regression: D-Bus `ay` (e.g. a GATT characteristic value) arrives as
    // signed java.lang.Byte values, but the declared type is List<UByte>. Deserialization
    // must box each element into UByte; otherwise reading it throws
    // "class java.lang.Byte cannot be cast to class kotlin.UByte".
    @Test
    fun deserialize_ayByteArray_coercesSignedBytesToUByteList() {
        val message = createPlainMessage()
        message.payload.add(listOf<Byte>(0xBF.toByte(), 0x01, 0x02))

        val result = message.deserialize<List<UByte>>()

        assertEquals(listOf<UByte>(0xBFu, 0x01u, 0x02u), result)
    }
}
