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
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class JvmScaffoldTest {
    @Test
    fun createBusConnection_hasUniqueName() {
        val connection = createBusConnection()
        assertTrue(connection.uniqueName.value.isNotBlank())
    }

    @Test
    fun proxySyncCall_isExplicitlyUnsupported() {
        val proxy = createProxy(ServiceName("org.example"), ObjectPath("/org/example"))
        val call = proxy.createMethodCall(InterfaceName("org.example"), MethodName("Ping"))

        assertFailsWith<SdbusException> {
            proxy.callMethod(call)
        }
    }

    @Test
    fun proxyCall_usesStaticDispatchRegistry() {
        JvmStaticDispatch.register(
            objectPath = "/org/example",
            interfaceName = "org.example.Static",
            methodName = "Add",
            argCount = 2
        ) { args ->
            (args[0] as Int) + (args[1] as Int)
        }
        try {
            val proxy = createProxy(ServiceName("org.example"), ObjectPath("/org/example"))
            val call = proxy.createMethodCall(
                InterfaceName("org.example.Static"),
                MethodName("Add")
            )
            call.append(2)
            call.append(3)

            val reply = proxy.callMethod(call)
            reply.rewind(false)
            assertEquals(5, reply.readInt())
        } finally {
            JvmStaticDispatch.unregister(
                objectPath = "/org/example",
                interfaceName = "org.example.Static",
                methodName = "Add",
                argCount = 2
            )
        }
    }

    @Test
    fun addVTable_autoRegistersStaticDispatchAndUnregistersOnRelease() {
        val connection = createBusConnection()
        val path = ObjectPath("/org/example/auto")
        val obj = createObject(connection, path)
        val registration = obj.addVTable(InterfaceName("org.example.Auto")) {
            method(MethodName("Add")) {
                call { a: Int, b: Int -> a + b }
            }
        }
        val proxy = createProxy(ServiceName("org.example"), path)
        val call = proxy.createMethodCall(InterfaceName("org.example.Auto"), MethodName("Add"))
        call.append(4)
        call.append(6)

        val reply = proxy.callMethod(call)
        reply.rewind(false)
        assertEquals(10, reply.readInt())

        registration.release()
        assertFailsWith<SdbusException> {
            proxy.callMethod(call)
        }
    }

    @Test
    fun addVTable_supportsAsyncTypedMethodHandlers() {
        val connection = createBusConnection()
        val path = ObjectPath("/org/example/async")
        val obj = createObject(connection, path)
        val registration = obj.addVTable(InterfaceName("org.example.Async")) {
            method(MethodName("Add")) {
                asyncCall { a: Int, b: Int -> a + b }
            }
        }
        try {
            val result = createProxy(ServiceName("org.example"), path).callMethod<Int>(
                InterfaceName("org.example.Async"),
                MethodName("Add")
            ) {
                call(11, 8)
            }
            assertEquals(19, result)
        } finally {
            registration.release()
            obj.release()
        }
    }

    @Test
    fun proxyCallMethodAsync_callbackReceivesTypedResult() {
        val connection = createBusConnection()
        val path = ObjectPath("/org/example/async/callback")
        val obj = createObject(connection, path)
        val registration = obj.addVTable(InterfaceName("org.example.AsyncCallback")) {
            method(MethodName("Add")) {
                call { a: Int, b: Int -> a + b }
            }
        }
        try {
            val proxy = createProxy(ServiceName("org.example"), path)
            val call = proxy.createMethodCall(
                InterfaceName("org.example.AsyncCallback"),
                MethodName("Add")
            )
            call.append(3)
            call.append(4)

            val latch = CountDownLatch(1)
            val resultRef = AtomicReference<Int?>(null)
            val errorRef = AtomicReference<SdbusException?>(null)
            val pending = proxy.callMethodAsync(call) { reply, error ->
                errorRef.set(error)
                if (error == null) {
                    reply.rewind(false)
                    resultRef.set(reply.readInt())
                }
                latch.countDown()
            }

            // NB: do not assert pending.isPending() here — on a fast backend (the owned
            // wire connection) the reply can arrive and fire the callback before this line
            // runs, making isPending() legitimately false. See #97. The post-completion
            // !isPending() assertion below verifies the call resolves.
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            assertEquals(null, errorRef.get())
            assertEquals(7, resultRef.get())
            assertTrue(!pending.isPending())
        } finally {
            registration.release()
            obj.release()
        }
    }

    @Test
    fun proxyCallMethodAsync_suspendReturnsTypedResult() = runBlocking {
        val connection = createBusConnection()
        val path = ObjectPath("/org/example/async/suspend")
        val obj = createObject(connection, path)
        val registration = obj.addVTable(InterfaceName("org.example.AsyncSuspend")) {
            method(MethodName("Mul")) {
                call { a: Int, b: Int -> a * b }
            }
        }
        try {
            val proxy = createProxy(ServiceName("org.example"), path)
            val result = proxy.callMethodAsync<Int>(
                InterfaceName("org.example.AsyncSuspend"),
                MethodName("Mul")
            ) {
                call(6, 7)
            }
            assertEquals(42, result)
        } finally {
            registration.release()
            obj.release()
        }
    }
}
