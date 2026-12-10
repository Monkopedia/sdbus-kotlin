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

import com.monkopedia.sdbus.internal.jvmdbus.JvmDbusConnection
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

class JvmConnectionMockkTest {
    @Test
    fun delegatesLifecycleAndTimeoutCallsToBackend() = runTest {
        val backend = mockk<JvmDbusConnection>()
        val connection = JvmConnection(backend)
        val timeout = 5.seconds
        val message = createPlainMessage()
        val unique = BusName(":jvm-mock")

        every { backend.startEventLoop() } just Runs
        coEvery { backend.stopEventLoop() } just Runs
        every { backend.currentlyProcessedMessage() } returns message
        every { backend.setMethodCallTimeout(timeout) } just Runs
        every { backend.getMethodCallTimeout() } returns timeout
        every { backend.uniqueName() } returns unique
        every { backend.release() } just Runs

        connection.startEventLoop()
        connection.stopEventLoop()
        assertEquals(message, connection.currentlyProcessedMessage)
        connection.methodCallTimeout = timeout
        assertEquals(timeout, connection.methodCallTimeout)
        assertEquals(unique, connection.uniqueName)
        connection.release()

        verify(exactly = 1) { backend.startEventLoop() }
        coVerify(exactly = 1) { backend.stopEventLoop() }
        verify(exactly = 1) { backend.currentlyProcessedMessage() }
        verify(exactly = 1) { backend.setMethodCallTimeout(timeout) }
        verify(exactly = 1) { backend.getMethodCallTimeout() }
        verify(exactly = 1) { backend.uniqueName() }
        verify(exactly = 1) { backend.release() }
    }

    @Test
    fun delegatesMatchAndNameCallsToBackend() {
        val backend = mockk<JvmDbusConnection>()
        val connection = JvmConnection(backend)
        val matchResource = mockk<Resource>()
        val managerResource = mockk<Resource>()
        val objectPath = ObjectPath("/com/example")
        val match = "type='signal'"
        val service = ServiceName("com.example.Test")
        val callback: MessageHandler = {}

        every { backend.addObjectManager(objectPath) } returns managerResource
        every { backend.addMatch(match, callback) } returns matchResource
        every { backend.requestName(service, 0u) } returns RequestNameReply.PRIMARY_OWNER
        every { backend.releaseName(service) } just Runs

        assertEquals(managerResource, connection.addObjectManager(objectPath))
        assertEquals(matchResource, connection.addMatch(match, callback))
        assertEquals(RequestNameReply.PRIMARY_OWNER, connection.requestName(service))
        connection.releaseName(service)

        verify(exactly = 1) { backend.addObjectManager(objectPath) }
        verify(exactly = 1) { backend.addMatch(match, callback) }
        verify(exactly = 1) { backend.requestName(service, 0u) }
        verify(exactly = 1) { backend.releaseName(service) }
    }
}
