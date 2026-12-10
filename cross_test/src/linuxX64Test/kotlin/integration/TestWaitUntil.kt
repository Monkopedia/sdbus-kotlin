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

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.AtomicBoolean
import platform.posix.usleep

inline fun waitUntil(condition: () -> Boolean, timeout: Duration = 5.seconds): Boolean {
    var elapsed = Duration.ZERO
    val step = 5.milliseconds
    while (!condition()) {
        usleep(step.inWholeMicroseconds.toUInt())
        elapsed += step
        if (elapsed > timeout) return false
    }
    return true
}

inline fun waitUntil(flag: AtomicBoolean, timeout: Duration = 5.seconds): Boolean = waitUntil({
    flag.value
}, timeout)
