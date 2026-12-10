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
import com.monkopedia.sdbus.MethodCall
import com.monkopedia.sdbus.MethodName
import com.monkopedia.sdbus.MethodReply
import com.monkopedia.sdbus.ObjectPath
import com.monkopedia.sdbus.Proxy
import com.monkopedia.sdbus.ServiceName
import com.monkopedia.sdbus.addVTable
import com.monkopedia.sdbus.createBusConnection
import com.monkopedia.sdbus.createObject
import com.monkopedia.sdbus.createProxy
import com.monkopedia.sdbus.deserialize
import com.monkopedia.sdbus.method
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking

/**
 * A handler sees the caller's unique name as `currentlyProcessedMessage.sender`, whichever way
 * the raw call was made. Native gets it from the bus on every path. On JVM a same-process call
 * skips the bus, so each dispatch path stamps it itself; `MethodCall.send` used to leave it null
 * while proxy `callMethod` stamped it (#324).
 */
class MethodCallSenderParityTest {

    @Test
    fun handlerSeesCallerUniqueName_viaProxyCallMethod() =
        assertHandlerSeesCaller("viaProxy") { proxy, call -> proxy.callMethod(call) }

    @Test
    fun handlerSeesCallerUniqueName_viaSendWithoutDeadline() =
        assertHandlerSeesCaller("viaSendInf") { _, call -> call.send(Duration.INFINITE) }

    @Test
    fun handlerSeesCallerUniqueName_viaSendWithDeadline() =
        assertHandlerSeesCaller("viaSendDeadline") { _, call -> call.send(5.seconds) }

    private fun assertHandlerSeesCaller(
        suffix: String,
        invoke: (Proxy, MethodCall) -> MethodReply
    ) {
        val id = Random.nextInt(100_000, 999_999)
        val base = "com.monkopedia.sdbus.sender.$suffix$id"
        val service = ServiceName(base)
        val path = ObjectPath("/com/monkopedia/sdbus/sender/$suffix$id")
        val iface = InterfaceName("$base.Interface")
        val serverConnection = createBusConnection(service)
        val proxyConnection = createBusConnection()
        val obj = createObject(serverConnection, path)
        val registration = obj.addVTable(iface) {
            method(MethodName("WhoCalled")) {
                call<String> { obj.currentlyProcessedMessage.sender?.value ?: "<null>" }
            }
        }
        serverConnection.startEventLoop()
        val proxy = createProxy(proxyConnection, service, path, runEventLoopThread = false)

        try {
            val call = proxy.createMethodCall(iface, MethodName("WhoCalled"))
            val seen = invoke(proxy, call).deserialize<String>()
            assertEquals(proxyConnection.uniqueName.value, seen, "handler-side sender")
        } finally {
            runBlocking {
                proxyConnection.stopEventLoop()
                serverConnection.stopEventLoop()
            }
            registration.release()
            proxy.release()
            obj.release()
            proxyConnection.release()
            serverConnection.release()
        }
    }
}
