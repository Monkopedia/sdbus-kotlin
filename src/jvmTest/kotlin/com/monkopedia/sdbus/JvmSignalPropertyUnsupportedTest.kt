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

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JvmSignalPropertyUnsupportedTest {
    @Test
    fun objectEmitSignal_isSupported() {
        val connection = createBusConnection()
        val obj = createObject(connection, ObjectPath("/org/example/unsupported/signal"))
        val signal = obj.createSignal(
            InterfaceName("org.example.Unsupported"),
            SignalName("Changed")
        )

        try {
            obj.emitSignal(signal)
        } finally {
            obj.release()
            connection.release()
        }
    }

    @Test
    fun objectEmitPropertiesChanged_isSupported() {
        val service = ServiceName("org.example.Unsupported.Properties")
        val path = ObjectPath("/org/example/unsupported/properties")
        val iface = InterfaceName("org.example.Unsupported")
        val serverConnection = createBusConnection(service)
        val proxyConnection = createBusConnection()
        val obj = createObject(serverConnection, path)
        serverConnection.startEventLoop()
        proxyConnection.startEventLoop()
        val proxy = createProxy(proxyConnection, service, path)
        val latch = CountDownLatch(1)
        val seenMember = arrayOf<String?>(null)

        try {
            val signalResource = proxy.registerSignalHandler(
                InterfaceName("org.freedesktop.DBus.Properties"),
                SignalName("PropertiesChanged")
            ) { message ->
                seenMember[0] = message.memberName?.value
                latch.countDown()
            }
            obj.emitPropertiesChangedSignal(iface)
            obj.emitPropertiesChangedSignal(iface, listOf(PropertyName("state")))
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals("PropertiesChanged", seenMember[0])
            signalResource.release()
        } finally {
            proxy.release()
            obj.release()
            proxyConnection.release()
            serverConnection.release()
        }
    }
}
