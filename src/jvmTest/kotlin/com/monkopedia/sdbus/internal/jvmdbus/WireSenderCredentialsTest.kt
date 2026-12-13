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
package com.monkopedia.sdbus.internal.jvmdbus

import com.monkopedia.sdbus.Message
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Unit coverage for the sender credentials the JVM backend attaches to a message from one of its
 * own connections (issues #247, #260), in both halves: which column or line of `/proc/<pid>/status`
 * each id is read from, and which field each id is then written to.
 *
 * Every case here supplies ids that DIFFER from one another. That is the point: on any real
 * process the effective ids equal the real ones, so a case built from this process's own identity
 * cannot see the difference between reading the effective id and copying the real one, and would
 * stay green with #247's substitution restored.
 */
class WireSenderCredentialsTest {

    // A real /proc/self/status prologue, trimmed to the lines that matter, with the real id
    // deliberately different from the effective one.
    private val status = listOf(
        "Name:\tjava",
        "Pid:\t4711",
        "Uid:\t1000\t4242\t4242\t1000",
        "Gid:\t1000\t4343\t4343\t1000",
        "Groups:\t10 1000"
    ).joinToString("\n")

    @Test
    fun readsTheEffectiveColumnNotTheRealOne() {
        assertEquals(
            4242u,
            effectiveIdFromProcStatus(status, "Uid:"),
            "Uid: line is real/effective/saved/fs, so the effective uid is the SECOND value " +
                "(4242); reading the first (1000) reports the real uid as the effective one"
        )
        assertEquals(
            4343u,
            effectiveIdFromProcStatus(status, "Gid:"),
            "Gid: line is real/effective/saved/fs, so the effective gid is the SECOND value " +
                "(4343); reading the first (1000) reports the real gid as the effective one"
        )
    }

    @Test
    fun unparseableStatusYieldsNoIdRatherThanAWrongOne() {
        assertNull(effectiveIdFromProcStatus("", "Uid:"))
        assertNull(effectiveIdFromProcStatus("Uid:\t1000\n", "Uid:"), "no effective column")
        assertNull(effectiveIdFromProcStatus("Uid:\t1000\tnobody\n", "Uid:"), "not a number")
    }

    @Test
    fun everyIdComesFromItsOwnColumnOfTheStatusFile() {
        // Issue #260: uid/gid/groups used to come from UnixSystem. Every id now comes from the
        // status text, each from its own column, so real != effective is visible in both pairs.
        val creds = wireCredentialsFromProcStatus(pid = 4711, status = status, selinuxContext = "c")

        assertEquals(4711, creds.pid)
        assertEquals(1000u, creds.uid, "uid is the REAL (first) column of Uid:, not 4242")
        assertEquals(4242u, creds.euid)
        assertEquals(1000u, creds.gid, "gid is the REAL (first) column of Gid:, not 4343")
        assertEquals(4343u, creds.egid)
        assertEquals(listOf(10u, 1000u), creds.supplementaryGids)
        assertEquals("c", creds.selinuxContext)
    }

    @Test
    fun realGidFollowsTheRealColumnEvenWhenItDiffersFromTheLoginGid() {
        // UnixSystem reported the passwd (login) gid; a process whose running real gid differs
        // from it (here 2000 vs a passwd gid of 1000) must report the RUNNING real gid.
        val creds = wireCredentialsFromProcStatus(
            pid = null,
            status = "Uid:\t1000\t1000\t1000\t1000\nGid:\t2000\t2000\t2000\t2000\nGroups:\t1000\n",
            selinuxContext = null
        )
        assertEquals(2000u, creds.gid)
    }

    @Test
    fun emptyGroupsLineIsNoSupplementaryGroupsNotUnknown() {
        assertEquals(emptyList(), supplementaryGidsFromProcStatus("Uid:\t1\t1\t1\t1\nGroups:\t\n"))
        assertEquals(emptyList(), supplementaryGidsFromProcStatus("Groups:"))
        assertEquals(listOf(7u), supplementaryGidsFromProcStatus("Groups:\t7 \n"))
    }

    @Test
    fun missingOrMalformedGroupsLineYieldsNullNotAPartialList() {
        assertNull(supplementaryGidsFromProcStatus("Uid:\t1\t1\t1\t1\n"), "no Groups: line")
        assertNull(supplementaryGidsFromProcStatus("Groups:\t10 wheel 1000\n"), "not a number")
    }

    @Test
    fun unreadableStatusLeavesEveryProcIdNull() {
        // /proc unavailable: the ids stay unset so their accessors throw, and pid / SELinux (read
        // from their own sources) are unaffected.
        val creds = wireCredentialsFromProcStatus(pid = 9, status = null, selinuxContext = "ctx")
        assertEquals(WireSenderCredentials(9, null, null, null, null, null, "ctx"), creds)
    }

    @Test
    fun aMalformedLineNullsOnlyTheIdsItCarries() {
        val creds = wireCredentialsFromProcStatus(
            pid = null,
            status = "Uid:\tnobody\nGid:\t5\t6\t6\t5\nGroups:\t5\n",
            selinuxContext = null
        )
        assertNull(creds.uid)
        assertNull(creds.euid)
        assertEquals(5u, creds.gid)
        assertEquals(6u, creds.egid)
        assertEquals(listOf(5u), creds.supplementaryGids)
    }

    @Test
    fun liveValuesMatchWhatUnixSystemReportedForThisProcess() {
        // Two-sided control against the source #260 removed. On this runner the passwd gid is the
        // running real gid, so the old and new sources must agree here; where they could differ
        // (real != effective, login gid != real gid) is pinned by the crafted cases above.
        val unix = com.sun.security.auth.module.UnixSystem()
        val creds = readLocalProcessWireCredentials()

        // Non-null first, so the equalities below cannot pass as null == null.
        val uid = assertNotNull(creds.uid, "uid unread from /proc/self/status")
        val gid = assertNotNull(creds.gid, "gid unread from /proc/self/status")
        val groups = assertNotNull(creds.supplementaryGids, "Groups: unread")
        assertNotNull(creds.euid)
        assertNotNull(creds.egid)

        assertEquals(unix.uid.toUInt(), uid)
        assertEquals(unix.gid.toUInt(), gid)
        assertEquals(unix.groups.map { it.toUInt() }.toSet(), groups.toSet())

        // Other side: the comparison can fail. Shift each id in the live text and the parsed value
        // must stop matching UnixSystem, so a parser that ignored its input would be caught.
        val live = java.io.File("/proc/self/status").readText()
        val shifted = live.lineSequence().joinToString("\n") { line ->
            when {
                line.startsWith("Uid:") -> "Uid:\t${unix.uid + 1}\t${unix.uid + 1}"
                line.startsWith("Gid:") -> "Gid:\t${unix.gid + 1}\t${unix.gid + 1}"
                line.startsWith("Groups:") -> "Groups:\t${(unix.groups.maxOrNull() ?: 0L) + 1}"
                else -> line
            }
        }
        val wrong = wireCredentialsFromProcStatus(null, shifted, null)
        assertNotEquals(unix.uid.toUInt(), wrong.uid)
        assertNotEquals(unix.gid.toUInt(), wrong.gid)
        assertNotEquals(unix.groups.map { it.toUInt() }.toSet(), wrong.supplementaryGids?.toSet())
    }

    @Test
    fun eachIdIsWrittenToItsOwnField() {
        val sender = ":1.247-${System.nanoTime()}"
        val creds = WireSenderCredentials(
            pid = 11,
            uid = 22u,
            euid = 33u,
            gid = 44u,
            egid = 55u,
            supplementaryGids = listOf(66u),
            selinuxContext = "unconfined_u:unconfined_r:unconfined_t"
        )
        LocalJvmServiceRegistry.registerLocalUniqueName(sender)
        val stamped = try {
            Message.Metadata(sender = sender).withLocalSenderCredentials(sender, creds)
        } finally {
            LocalJvmServiceRegistry.unregisterLocalUniqueName(sender)
        }

        assertEquals(11, stamped.credsPid)
        assertEquals(22u, stamped.credsUid)
        assertEquals(33u, stamped.credsEuid, "credsEuid must carry the euid, not the uid (22)")
        assertEquals(44u, stamped.credsGid)
        assertEquals(55u, stamped.credsEgid, "credsEgid must carry the egid, not the gid (44)")
        assertEquals(listOf(66u), stamped.credsSupplementaryGids)
        assertEquals(creds.selinuxContext, stamped.selinuxContext)
    }

    @Test
    fun peerCredFillsPidEuidEgidAndNothingElse() {
        // SO_PEERCRED's uid/gid are the peer's EFFECTIVE ids (the kernel's cred_to_ucred copies
        // euid/egid, and sd-bus files them as SD_BUS_CREDS_EUID/EGID). Distinct values, so a
        // mapping that wrote them to the real-id fields, or to both, is visible (#340).
        assertEquals(
            WireSenderCredentials(
                pid = 11,
                uid = null,
                euid = 33u,
                gid = null,
                egid = 55u,
                supplementaryGids = null,
                selinuxContext = null
            ),
            wireCredentialsFromPeerCred(pid = 11, uid = 33, gid = 55)
        )
    }

    @Test
    fun peerCredFieldsTheSocketDidNotReportStayAbsent() {
        // junixsocket reports -1 for an id it could not read; (uid_t)-1 is never a real id.
        assertNull(wireCredentialsFromPeerCred(pid = -1, uid = -1, gid = -1))
        assertNull(wireCredentialsFromPeerCred(pid = 0, uid = 0xFFFF_FFFFL, gid = 0xFFFF_FFFFL))
        assertEquals(
            WireSenderCredentials(null, null, 7u, null, null, null, null),
            wireCredentialsFromPeerCred(pid = -1, uid = 7, gid = -1)
        )
        // Root is a real id, not a missing one.
        assertEquals(0u, wireCredentialsFromPeerCred(pid = 1, uid = 0, gid = 0)?.euid)
    }

    @Test
    fun peerCredentialsReplaceTheLocalLookupWhateverTheClaimedSender() {
        // A direct peer claiming one of OUR names gets ITS socket credentials, or none -- never
        // this process's, which is what the local-registry path would hand it (#340).
        val sender = ":1.340-${System.nanoTime()}"
        val peer = WireSenderCredentials(77, null, 88u, null, 99u, null, null)
        LocalJvmServiceRegistry.registerLocalUniqueName(sender)
        try {
            val stamped = Message.Metadata(sender = sender).withPeerCredentials(peer)
            assertEquals(77, stamped.credsPid)
            assertEquals(88u, stamped.credsEuid)
            assertEquals(99u, stamped.credsEgid)
            assertNull(stamped.credsUid)
            assertNull(stamped.credsGid)
            assertNull(stamped.credsSupplementaryGids)
            assertNull(stamped.selinuxContext)

            val none = Message.Metadata(sender = sender).withPeerCredentials(null)
            assertEquals(Message.Metadata(sender = sender), none)
        } finally {
            LocalJvmServiceRegistry.unregisterLocalUniqueName(sender)
        }
    }

    @Test
    fun aSenderThatIsNotOneOfOurConnectionsGetsNoCredentials() {
        val creds = WireSenderCredentials(1, 2u, 3u, 4u, 5u, listOf(6u), "ctx")
        val stamped = Message.Metadata(sender = ":1.not-ours")
            .withLocalSenderCredentials(":1.not-ours", creds)

        assertNull(stamped.credsUid)
        assertNull(stamped.credsEuid)
        assertNull(stamped.credsEgid)
    }
}
