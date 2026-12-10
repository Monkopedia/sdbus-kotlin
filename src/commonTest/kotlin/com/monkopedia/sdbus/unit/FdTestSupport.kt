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
package com.monkopedia.sdbus.unit

internal expect object FdTestSupport {
    /**
     * Aborts the calling test unless [com.monkopedia.sdbus.UnixFd] owns the descriptors it wraps —
     * `dup(2)` on construction, `close(2)` on release — which is the only contract the UnixFd
     * suites assert. Native always provides it. On JVM it needs junixsocket's native support, and
     * without it the test is reported as skipped (or failed, where CI requires the support), never
     * as a pass (#245).
     */
    fun requireFdOwnershipSemantics()
    fun createPipePair(): Pair<Int, Int>
    fun closeFd(fd: Int): Int
}
