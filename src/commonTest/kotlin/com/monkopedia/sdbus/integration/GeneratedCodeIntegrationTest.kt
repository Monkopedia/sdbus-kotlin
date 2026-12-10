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

import com.example.myservice1.InterestingInterfaceAdaptor
import com.example.myservice1.InterestingInterfaceProxy
import com.monkopedia.sdbus.ObjectPath
import com.monkopedia.sdbus.ServiceName
import com.monkopedia.sdbus.createBusConnection
import com.monkopedia.sdbus.createObject
import com.monkopedia.sdbus.createProxy
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

class GeneratedCodeIntegrationTest {
    @Test
    fun generatedProxyAndAdaptor_roundTripWithRealBus() = runBlocking {
        val id = Random.nextInt(100_000, 999_999)
        val service = ServiceName("com.monkopedia.sdbus.generated.case$id")
        val path = ObjectPath("/com/monkopedia/sdbus/generated/case$id")
        val serverConnection = createBusConnection(service)
        val proxyConnection = createBusConnection()
        val obj = createObject(serverConnection, path)
        val adaptor = object : InterestingInterfaceAdaptor(obj) {
            private var nextId = 1u

            override suspend fun addContact(name: String, email: String): UInt {
                val assigned = nextId
                nextId += 1u
                return assigned
            }
        }
        adaptor.register()
        serverConnection.startEventLoop()
        proxyConnection.startEventLoop()
        val rawProxy = createProxy(proxyConnection, service, path)
        val proxy = InterestingInterfaceProxy(rawProxy)

        try {
            assertEquals(1u, proxy.addContact("alpha", "alpha@example.com"))
            assertEquals(2u, proxy.addContact("beta", "beta@example.com"))
        } finally {
            rawProxy.release()
            obj.release()
            proxyConnection.stopEventLoop()
            serverConnection.stopEventLoop()
            proxyConnection.release()
            serverConnection.release()
        }
    }
}
