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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PendingAsyncCallJvmTest {
    @Test
    fun release_invokesCancelActionOnlyOnce() {
        var cancelCount = 0
        val pending = PendingAsyncCall(
            cancelAction = { cancelCount += 1 },
            isPendingAction = { true }
        )

        pending.release()
        pending.release()

        assertFalse(pending.isPending())
        assertEquals(1, cancelCount)
    }

    @Test
    fun isPending_reflectsDelegateUntilReleased() {
        var state = true
        val pending = PendingAsyncCall(
            cancelAction = {},
            isPendingAction = { state }
        )

        assertTrue(pending.isPending())
        state = false
        assertFalse(pending.isPending())
        state = true
        pending.release()
        assertFalse(pending.isPending())
    }
}
