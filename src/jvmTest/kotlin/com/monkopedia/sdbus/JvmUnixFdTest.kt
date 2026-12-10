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
import kotlin.test.assertNotEquals
import org.junit.Assume.assumeTrue

class JvmUnixFdTest {
    @Test
    fun constructorFromFd_duplicatesDescriptorWhenSupported() {
        // junixsocket's native support is genuinely optional (it ships binaries per platform), so
        // record a real skip rather than an early return JUnit would report as a pass (#227).
        assumeTrue(
            "junixsocket's native fd support is unavailable on this platform, so descriptor " +
                "duplication cannot be exercised.",
            JvmUnixFdSupport.supportsFdDuplicationSemantics
        )

        val first = UnixFd(0)
        val second = UnixFd(first.fd)
        try {
            assertNotEquals(first.fd, second.fd, "Expected duplicated descriptor")
        } finally {
            second.release()
            first.release()
        }
    }
}
