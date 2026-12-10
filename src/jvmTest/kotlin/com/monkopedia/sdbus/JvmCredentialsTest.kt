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

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * External (real-bus) coverage for the sender-credential surface on [Message] over the JVM wire
 * backend, read from a received signal whose sender is this same process (so the credentials
 * resolve to the running process). The JVM backend yields pid/uid/euid/gid/egid/supplementary-gids
 * as non-throwing values; [Message.seLinuxContext] is host-dependent — a label where SELinux is
 * enforcing, or a thrown [SdbusException] otherwise. The native backend covers the same surface
 * against the live POSIX identity in CredentialsIntegrationTest.
 *
 * Every id expectation is read from `/proc/self/status` (real = column 1, effective = column 2),
 * independently of the backend's parser. On the test runner real and effective agree, so only a
 * process whose effective identity differs from its real one can tell them apart; the column choice
 * itself is pinned by WireSenderCredentialsTest against crafted status text (issues #247, #260).
 *
 * Needs a real session bus, and every job that runs it wraps the build in `dbus-run-session`, so an
 * unreachable bus is a broken environment: the factory's throw is left to FAIL the test rather than
 * swallowed into an early return that JUnit would record as a pass (issue #227).
 */
class JvmCredentialsTest {

    // Read independently of the backend's own parser, so this is an oracle rather than a mirror.
    // The Uid:/Gid: lines are real, effective, saved-set, filesystem.
    private fun idOfThisProcess(prefix: String, column: Int): UInt =
        File("/proc/self/status").readLines()
            .first { it.startsWith(prefix) }
            .split('\t', ' ')
            .filter(String::isNotEmpty)[column]
            .toUInt()

    @Test
    fun receivedSignalResolvesSupportedCredentialsAndRejectsUnsupported() = runBlocking {
        val suffix = "creds${System.nanoTime()}"
        val service = ServiceName("com.monkopedia.sdbus.jvmcreds.$suffix")
        val objectPath = ObjectPath("/com/monkopedia/sdbus/jvmcreds$suffix")
        val interfaceName = InterfaceName("com.monkopedia.sdbus.jvmcreds.$suffix.Interface")
        val signalName = SignalName("Ping")
        val expectedPid = ProcessHandle.current().pid().toInt()
        val expectedUid = idOfThisProcess("Uid:", 1)
        val expectedGid = idOfThisProcess("Gid:", 1)
        val expectedEuid = idOfThisProcess("Uid:", 2)
        val expectedEgid = idOfThisProcess("Gid:", 2)

        val serverConnection = createSessionBusConnection(service)
        val proxyConnection = createSessionBusConnection()

        val pidSeen = CompletableDeferred<Int>()
        val uidSeen = CompletableDeferred<UInt>()
        val euidSeen = CompletableDeferred<UInt>()
        val gidSeen = CompletableDeferred<UInt>()
        val egidSeen = CompletableDeferred<UInt>()
        val supplementaryReadable = CompletableDeferred<Boolean>()
        val seLinuxDefiniteOutcome = CompletableDeferred<Boolean>()

        val obj = createObject(serverConnection, objectPath)
        serverConnection.startEventLoop()
        proxyConnection.startEventLoop()
        val proxy = createProxy(proxyConnection, service, objectPath)
        val signalRegistration = proxy.registerSignalHandler(interfaceName, signalName) { message ->
            if (!pidSeen.isCompleted) {
                pidSeen.complete(message.credsPid)
                uidSeen.complete(message.credsUid)
                euidSeen.complete(message.credsEuid)
                gidSeen.complete(message.credsGid)
                egidSeen.complete(message.credsEgid)
                supplementaryReadable.complete(
                    runCatching { message.credsSupplementaryGids }.isSuccess
                )
                // SELinux context is host-dependent: a label where SELinux is enforcing, or a
                // thrown SdbusException where it is unavailable (e.g. the typical junixsocket/CI
                // case, which reports AccessDenied). Either is a valid contract outcome; what must
                // NOT happen is a leaked non-SdbusException. (Observed locally: AccessDenied.)
                seLinuxDefiniteOutcome.complete(
                    runCatching { message.seLinuxContext }
                        .fold({ true }, { it is SdbusException })
                )
            }
        }

        try {
            val signal = obj.createSignal(interfaceName, signalName)
            signal.append(1)
            signal.send()

            // Resolved to this same process, so each id must match the identity the kernel
            // reports for it — the effective ones read as effective, not as a copy of the real
            // ones (issue #247).
            assertEquals(expectedPid, withTimeout(2_000) { pidSeen.await() })
            assertEquals(expectedUid, withTimeout(2_000) { uidSeen.await() })
            assertEquals(
                expectedEuid,
                withTimeout(2_000) { euidSeen.await() },
                "Message.credsEuid must be this process's EFFECTIVE uid (/proc/self/status " +
                    "column 2 = $expectedEuid), not its real uid ($expectedUid)"
            )
            assertEquals(expectedGid, withTimeout(2_000) { gidSeen.await() })
            assertEquals(
                expectedEgid,
                withTimeout(2_000) { egidSeen.await() },
                "Message.credsEgid must be this process's EFFECTIVE gid (/proc/self/status " +
                    "column 2 = $expectedEgid), not its real gid ($expectedGid)"
            )
            assertTrue(withTimeout(2_000) { supplementaryReadable.await() })
            // seLinuxContext yielded a label or the documented SdbusException — never a leaked
            // unrelated exception type.
            assertTrue(withTimeout(2_000) { seLinuxDefiniteOutcome.await() })
        } finally {
            signalRegistration.release()
            proxy.release()
            obj.release()
            proxyConnection.stopEventLoop()
            serverConnection.stopEventLoop()
            proxyConnection.release()
            serverConnection.release()
        }
    }
}
