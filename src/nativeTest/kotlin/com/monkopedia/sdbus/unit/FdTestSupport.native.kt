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
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.monkopedia.sdbus.unit

import kotlinx.cinterop.IntVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.posix.close
import platform.posix.pipe

internal actual object FdTestSupport {
    actual fun requireFdOwnershipSemantics() = Unit

    actual fun createPipePair(): Pair<Int, Int> = memScoped {
        val pair = allocArray<IntVar>(2)
        check(pipe(pair) == 0) { "pipe failed" }
        pair[0] to pair[1]
    }

    actual fun closeFd(fd: Int): Int = close(fd)
}
