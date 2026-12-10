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

import com.monkopedia.sdbus.internal.jvmdbus.JvmBusType
import com.monkopedia.sdbus.internal.jvmdbus.JvmDbusBackend
import com.monkopedia.sdbus.internal.jvmdbus.JvmDbusBackendProvider
import com.monkopedia.sdbus.internal.jvmdbus.JvmDbusConnection
import com.monkopedia.sdbus.internal.jvmdbus.JvmDbusObject
import com.monkopedia.sdbus.internal.jvmdbus.JvmDbusProxy
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration

class JvmFactoryMockkTest {
    private fun mockConnectionBackend(): JvmDbusConnection {
        val connection = mockk<JvmDbusConnection>(relaxed = true)
        every { connection.currentlyProcessedMessage() } returns createPlainMessage()
        every { connection.getMethodCallTimeout() } returns Duration.ZERO
        every { connection.uniqueName() } returns BusName(":jvm-factory")
        return connection
    }

    @Test
    fun createConnectionFactories_delegateExpectedBusTypeAndEndpoint() {
        val backend = mockk<JvmDbusBackend>()
        val connectionBackend = mockConnectionBackend()
        val serviceName = ServiceName("org.example.Factory")

        mockkObject(JvmDbusBackendProvider)
        try {
            every { JvmDbusBackendProvider.backend } returns backend
            every {
                backend.createConnection(any(), any(), any(), any())
            } returns connectionBackend

            createBusConnection()
            createBusConnection(serviceName)
            createSystemBusConnection()
            createSystemBusConnection(serviceName)
            createSessionBusConnection()
            createSessionBusConnection(serviceName)
            createSessionBusConnection("unix:path=/tmp/session")
            createDirectBusConnection("unix:path=/tmp/direct")

            verify(exactly = 1) {
                backend.createConnection(JvmBusType.DEFAULT, null, null, null)
            }
            verify(exactly = 1) {
                backend.createConnection(JvmBusType.DEFAULT, null, serviceName, null)
            }
            verify(exactly = 1) {
                backend.createConnection(JvmBusType.SYSTEM, null, null, null)
            }
            verify(exactly = 1) {
                backend.createConnection(JvmBusType.SYSTEM, null, serviceName, null)
            }
            verify(exactly = 1) {
                backend.createConnection(JvmBusType.SESSION, null, null, null)
            }
            verify(exactly = 1) {
                backend.createConnection(JvmBusType.SESSION, null, serviceName, null)
            }
            verify(exactly = 1) {
                backend.createConnection(
                    JvmBusType.SESSION_ADDRESS,
                    "unix:path=/tmp/session",
                    null,
                    null
                )
            }
            verify(exactly = 1) {
                backend.createConnection(
                    JvmBusType.DIRECT_ADDRESS,
                    "unix:path=/tmp/direct",
                    null,
                    null
                )
            }
        } finally {
            unmockkObject(JvmDbusBackendProvider)
        }
    }

    @Test
    fun createProxyFactory_delegatesToBackendWithExplicitConnection() {
        val backend = mockk<JvmDbusBackend>()
        val connectionBackend = mockConnectionBackend()
        val proxyBackend = mockk<JvmDbusProxy>(relaxed = true)
        val connection = JvmConnection(connectionBackend)
        val destination = ServiceName("org.example.Proxy")
        val objectPath = ObjectPath("/org/example/proxy")

        mockkObject(JvmDbusBackendProvider)
        try {
            every { JvmDbusBackendProvider.backend } returns backend
            every {
                backend.createProxy(connection, destination, objectPath, false)
            } returns proxyBackend

            val proxy = createProxy(
                connection,
                destination,
                objectPath,
                runEventLoopThread = false
            )

            assertEquals(objectPath, proxy.objectPath)
            assertEquals(connection, proxy.connection)
            verify(exactly = 1) {
                backend.createProxy(connection, destination, objectPath, false)
            }
        } finally {
            unmockkObject(JvmDbusBackendProvider)
        }
    }

    @Test
    fun createProxyFactory_defaultOverloadCreatesDefaultConnectionThenProxy() {
        val backend = mockk<JvmDbusBackend>()
        val connectionBackend = mockConnectionBackend()
        val proxyBackend = mockk<JvmDbusProxy>(relaxed = true)
        val destination = ServiceName("org.example.Proxy.Default")
        val objectPath = ObjectPath("/org/example/proxy/default")
        val createdConnection = slot<Connection>()

        mockkObject(JvmDbusBackendProvider)
        try {
            every { JvmDbusBackendProvider.backend } returns backend
            every {
                backend.createConnection(JvmBusType.DEFAULT, null, null, null)
            } returns connectionBackend
            every {
                backend.createProxy(capture(createdConnection), destination, objectPath, true)
            } returns proxyBackend

            val proxy = createProxy(destination, objectPath)

            assertEquals(objectPath, proxy.objectPath)
            val wrapped = createdConnection.captured as JvmConnection
            assertEquals(connectionBackend, wrapped.backend)
            verify(exactly = 1) {
                backend.createConnection(JvmBusType.DEFAULT, null, null, null)
            }
            verify(exactly = 1) {
                backend.createProxy(any(), destination, objectPath, true)
            }
        } finally {
            unmockkObject(JvmDbusBackendProvider)
        }
    }

    @Test
    fun createObjectFactory_delegatesToBackend() {
        val backend = mockk<JvmDbusBackend>()
        val connectionBackend = mockConnectionBackend()
        val objectBackend = mockk<JvmDbusObject>(relaxed = true)
        val connection = JvmConnection(connectionBackend)
        val objectPath = ObjectPath("/org/example/object")

        mockkObject(JvmDbusBackendProvider)
        try {
            every { JvmDbusBackendProvider.backend } returns backend
            every { backend.createObject(connection, objectPath) } returns objectBackend

            val obj = createObject(connection, objectPath)

            assertEquals(objectPath, obj.objectPath)
            assertEquals(connection, obj.connection)
            verify(exactly = 1) { backend.createObject(connection, objectPath) }
        } finally {
            unmockkObject(JvmDbusBackendProvider)
        }
    }

    @Test
    fun createConnectionFactory_propagatesBackendFailures() {
        val backend = mockk<JvmDbusBackend>()

        mockkObject(JvmDbusBackendProvider)
        try {
            every { JvmDbusBackendProvider.backend } returns backend
            every {
                backend.createConnection(JvmBusType.DEFAULT, null, null, null)
            } throws IllegalStateException("boom")

            val error = assertFailsWith<IllegalStateException> {
                createBusConnection()
            }
            assertEquals("boom", error.message)
        } finally {
            unmockkObject(JvmDbusBackendProvider)
        }
    }

    @Test
    fun createProxyAndObjectFactories_propagateBackendFailures() {
        val backend = mockk<JvmDbusBackend>()
        val connectionBackend = mockConnectionBackend()
        val connection = JvmConnection(connectionBackend)
        val destination = ServiceName("org.example.Failure")
        val path = ObjectPath("/org/example/failure")

        mockkObject(JvmDbusBackendProvider)
        try {
            every { JvmDbusBackendProvider.backend } returns backend
            every {
                backend.createProxy(connection, destination, path, true)
            } throws IllegalArgumentException("proxy failed")
            every {
                backend.createObject(connection, path)
            } throws IllegalStateException("object failed")

            assertEquals(
                "proxy failed",
                assertFailsWith<IllegalArgumentException> {
                    createProxy(connection, destination, path)
                }.message
            )
            assertEquals(
                "object failed",
                assertFailsWith<IllegalStateException> {
                    createObject(connection, path)
                }.message
            )
        } finally {
            unmockkObject(JvmDbusBackendProvider)
        }
    }
}
