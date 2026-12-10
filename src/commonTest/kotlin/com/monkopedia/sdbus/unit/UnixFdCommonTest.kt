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

import com.monkopedia.sdbus.UnixFd
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The ownership contract of [UnixFd]: the primary constructor `dup(2)`s, [UnixFd.adopt] takes the
 * descriptor as-is, and [UnixFd.release] closes what the instance owns. Every assertion is checked
 * against real descriptors; where the platform cannot provide that contract the suite is skipped
 * rather than asserting a weaker one (#245).
 */
class UnixFdCommonTest {
    @BeforeTest
    fun requireOwnershipSemantics() = FdTestSupport.requireFdOwnershipSemantics()

    @Test
    fun aUnixFd_CanBeConstructedFromPipeDescriptor() {
        val (readFd, writeFd) = FdTestSupport.createPipePair()
        val unixFd = UnixFd(readFd)
        assertTrue(unixFd.fd != readFd)
        assertEquals(0, FdTestSupport.closeFd(readFd))
        assertEquals(0, FdTestSupport.closeFd(writeFd))
    }

    @Test
    fun aUnixFd_AdoptsFdAsIsWhenRequested() {
        val (readFd, writeFd) = FdTestSupport.createPipePair()
        val unixFd = UnixFd.adopt(readFd)
        assertEquals(readFd, unixFd.fd)
        unixFd.release()
        assertEquals(-1, FdTestSupport.closeFd(readFd))
        assertEquals(0, FdTestSupport.closeFd(writeFd))
    }

    @Test
    fun aUnixFd_CanBeCopyConstructed() {
        val (readFd, writeFd) = FdTestSupport.createPipePair()
        val original = UnixFd.adopt(readFd)
        val copy = UnixFd(original)
        assertTrue(copy.fd != original.fd)
        original.release()
        copy.release()
        assertEquals(-1, FdTestSupport.closeFd(readFd))
        assertEquals(0, FdTestSupport.closeFd(writeFd))
    }

    @Test
    fun aUnixFd_ClosesOwnedDescriptorsAfterRelease() {
        val (readFd, writeFd) = FdTestSupport.createPipePair()
        val original = UnixFd.adopt(readFd)
        val copy = UnixFd(original)
        val originalFd = original.fd
        val copyFd = copy.fd

        original.release()
        copy.release()

        assertTrue(copyFd != originalFd)
        assertEquals(-1, FdTestSupport.closeFd(originalFd))
        assertEquals(-1, FdTestSupport.closeFd(copyFd))
        assertEquals(-1, FdTestSupport.closeFd(readFd))
        assertEquals(0, FdTestSupport.closeFd(writeFd))
    }

    @Test
    fun aUnixFd_ReleaseKeepsDescriptorClosable() {
        val (readFd, writeFd) = FdTestSupport.createPipePair()
        val unixFd = UnixFd.adopt(readFd)

        unixFd.release()

        assertEquals(-1, FdTestSupport.closeFd(unixFd.fd))
        assertEquals(-1, FdTestSupport.closeFd(readFd))
        assertEquals(0, FdTestSupport.closeFd(writeFd))
    }

    @Test
    fun aUnixFd_ReleaseIsIdempotent() {
        val (readFd, writeFd) = FdTestSupport.createPipePair()
        val unixFd = UnixFd.adopt(readFd)

        unixFd.release()
        unixFd.release()

        assertEquals(-1, FdTestSupport.closeFd(unixFd.fd))
        assertEquals(-1, FdTestSupport.closeFd(readFd))
        assertEquals(0, FdTestSupport.closeFd(writeFd))
    }
}
