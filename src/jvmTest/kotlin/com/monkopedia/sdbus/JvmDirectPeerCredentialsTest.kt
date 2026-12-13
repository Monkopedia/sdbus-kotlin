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

import com.monkopedia.sdbus.internal.jvmdbus.WireMessage
import com.monkopedia.sdbus.internal.jvmdbus.WireMessageFlags
import com.monkopedia.sdbus.internal.jvmdbus.WireMessageType
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * On a brokerless DIRECT connection nothing stamps `sender` — the single peer writes whatever it
 * likes there — so sender credentials must come from the socket (`SO_PEERCRED`), the way sd-bus
 * takes them on native, and never from looking the claimed name up locally (#340, #199).
 *
 * Every peer here claims a sender name that resolves to one of THIS process's connections, which
 * is exactly what used to make the JVM backend attach this process's credentials. Two things tell
 * the two sources apart, since a peer in this JVM is numerically "us":
 * - **fields** — the local path fills all seven; SO_PEERCRED carries only pid/euid/egid, so the
 *   real uid/gid, the supplementary groups and the SELinux label must be ABSENT (throw);
 * - **process** — a peer in a child JVM has a different pid, so `credsPid` must be the child's.
 */
class JvmDirectPeerCredentialsTest {

    private val iface = InterfaceName("com.monkopedia.sdbus.directcreds.Iface")
    private val path = ObjectPath("/com/monkopedia/sdbus/directcreds")
    private val claimedName = ServiceName("com.monkopedia.sdbus.directcreds.Claimed")

    private class Observed(val message: Message) {
        val pid = runCatching { message.credsPid }
        val uid = runCatching { message.credsUid }
        val euid = runCatching { message.credsEuid }
        val gid = runCatching { message.credsGid }
        val egid = runCatching { message.credsEgid }
        val supplementaryGids = runCatching { message.credsSupplementaryGids }
        val seLinuxContext = runCatching { message.seLinuxContext }
    }

    // Read independently of the backend's parser. Uid:/Gid: columns are real, effective, ....
    private fun effectiveIdOfThisProcess(prefix: String): UInt = File("/proc/self/status")
        .readLines()
        .first { it.startsWith(prefix) }
        .split('\t', ' ')
        .filter(String::isNotEmpty)[2]
        .toUInt()

    private fun signalClaiming(sender: String) = WireMessage(
        type = WireMessageType.SIGNAL,
        serial = 1,
        path = path.value,
        interfaceName = iface.value,
        member = "Ping",
        sender = sender,
        signature = "",
        body = emptyList()
    )

    private fun callClaiming(sender: String) = WireMessage(
        type = WireMessageType.METHOD_CALL,
        flags = WireMessageFlags.NO_REPLY_EXPECTED,
        serial = 2,
        path = path.value,
        interfaceName = iface.value,
        member = "WhoAmI",
        sender = sender,
        signature = "",
        body = emptyList()
    )

    private fun assertOnlyPeerCredFields(observed: Observed, what: String) {
        // These are what the local-process path used to fill in and SO_PEERCRED does not carry:
        // any value here came from this process, not from the socket.
        val leaked = listOf(
            "credsUid" to observed.uid,
            "credsGid" to observed.gid,
            "credsSupplementaryGids" to observed.supplementaryGids,
            "seLinuxContext" to observed.seLinuxContext
        ).filter { (_, result) -> result.isSuccess }
            .map { (name, result) -> "$name=${result.getOrNull()}" }
        assertTrue(
            leaked.isEmpty(),
            "$what on a DIRECT connection reported $leaked, which SO_PEERCRED does not carry: " +
                "they are this process's own credentials, attached because the peer-chosen " +
                "sender '${claimedName.value}' resolves locally. Each must be absent (throw)."
        )
        for (absent in listOf(observed.uid, observed.gid, observed.supplementaryGids)) {
            val error = absent.exceptionOrNull()
            assertTrue(error is SdbusException, "absent credential threw $error")
        }
    }

    @Test
    fun signalFromAPeerClaimingALocalNameCarriesTheSocketCredentialsNotOurs() {
        DirectPeer().use { peer ->
            val connection = createDirectBusConnection(peer.address)
            // In direct mode RequestName is synthesized as PRIMARY_OWNER, which publishes the name
            // into the process-wide local registry: the name the peer is about to claim.
            connection.requestName(claimedName)
            val seen = AtomicReference<Observed>()
            val delivered = CountDownLatch(1)
            val match = connection.addMatch(
                "type='signal',interface='${iface.value}',member='Ping'"
            ) { message ->
                seen.set(Observed(message))
                delivered.countDown()
            }
            try {
                peer.awaitConnected()
                peer.emit(signalClaiming(claimedName.value))
                assertTrue(delivered.await(10, TimeUnit.SECONDS), "signal was never delivered")
                val observed = seen.get()

                assertOnlyPeerCredFields(observed, "a signal")
                // The peer is this JVM, so the socket's answer is numerically ours -- what must
                // hold is that each field SO_PEERCRED does carry is present, in the right slot.
                assertEquals(ProcessHandle.current().pid().toInt(), observed.pid.getOrThrow())
                assertEquals(effectiveIdOfThisProcess("Uid:"), observed.euid.getOrThrow())
                assertEquals(effectiveIdOfThisProcess("Gid:"), observed.egid.getOrThrow())
            } finally {
                match.release()
                connection.release()
            }
        }
    }

    @Test
    fun signalsAndCallsFromAPeerInAnotherProcessCarryThatProcesssPid() {
        DirectPeerProcess().use { peer ->
            val ourPid = ProcessHandle.current().pid().toInt()
            assertNotEquals(ourPid.toLong(), peer.pid, "the peer must be a different process")

            val connection = createDirectBusConnection(peer.address)
            connection.requestName(claimedName)
            val signal = AtomicReference<Observed>()
            val served = AtomicReference<Observed>()
            val signalled = CountDownLatch(1)
            val called = CountDownLatch(1)
            val match = connection.addMatch(
                "type='signal',interface='${iface.value}',member='Ping'"
            ) { message ->
                signal.set(Observed(message))
                signalled.countDown()
            }
            val obj = createObject(connection, path)
            val registration = obj.addVTable(iface) {
                method(MethodName("WhoAmI")) {
                    call<Unit> {
                        served.set(Observed(obj.currentlyProcessedMessage))
                        called.countDown()
                    }
                }
            }
            try {
                peer.awaitConnected()
                peer.emit(signalClaiming(claimedName.value))
                peer.emit(callClaiming(claimedName.value))
                assertTrue(signalled.await(10, TimeUnit.SECONDS), "signal was never delivered")
                assertTrue(called.await(10, TimeUnit.SECONDS), "method call was never served")

                val received = listOf("a signal" to signal.get(), "a call" to served.get())
                for ((what, observed) in received) {
                    val pid = observed.pid.getOrElse {
                        fail(
                            "$what from the direct peer (pid ${peer.pid}) carried no credsPid " +
                                "($it); SO_PEERCRED names the peer, as sd-bus reports on native"
                        )
                    }
                    assertEquals(
                        peer.pid.toInt(),
                        pid,
                        "$what from the direct peer reported credsPid $pid; the peer is pid " +
                            "${peer.pid} and this JVM is pid $ourPid, so the credentials " +
                            "came from this process, not from the socket"
                    )
                    assertOnlyPeerCredFields(observed, what)
                }
            } finally {
                registration.release()
                obj.release()
                match.release()
                connection.release()
            }
        }
    }

    @Test
    fun aPropertySetFromAPeerInAnotherProcessCarriesThatProcesssPid() {
        // Properties.Set is served by its own dispatch entry, which rebuilds the message its
        // setter sees from the inbound call -- a separate place the credentials must be carried.
        DirectPeerProcess().use { peer ->
            val connection = createDirectBusConnection(peer.address)
            val seen = AtomicReference<Observed>()
            val setValue = AtomicReference<Int>()
            val set = CountDownLatch(1)
            var level = 0
            val obj = createObject(connection, path)
            val registration = obj.addVTable(iface) {
                prop(PropertyName("Level")) {
                    withGetter { level }
                    withSetter<Int> { value ->
                        level = value
                        seen.set(Observed(obj.currentlyProcessedMessage))
                        setValue.set(value)
                        set.countDown()
                    }
                }
            }
            try {
                peer.awaitConnected()
                peer.emit(
                    WireMessage(
                        type = WireMessageType.METHOD_CALL,
                        flags = WireMessageFlags.NO_REPLY_EXPECTED,
                        serial = 3,
                        path = path.value,
                        interfaceName = "org.freedesktop.DBus.Properties",
                        member = "Set",
                        sender = claimedName.value,
                        signature = "ssv",
                        body = listOf(iface.value, "Level", Message.JvmVariantPayload("i", 7))
                    )
                )
                assertTrue(set.await(10, TimeUnit.SECONDS), "Properties.Set was never served")
                assertEquals(7, setValue.get())
                val observed = seen.get()
                val pid = observed.pid.getOrElse {
                    fail(
                        "a Properties.Set from the direct peer (pid ${peer.pid}) reached its " +
                            "setter with no credsPid ($it); the setter's message must carry the " +
                            "peer's socket credentials like any other served call"
                    )
                }
                assertEquals(peer.pid.toInt(), pid, "setter saw credsPid $pid, not the peer's")
                assertOnlyPeerCredFields(observed, "a Properties.Set")
            } finally {
                registration.release()
                obj.release()
                connection.release()
            }
        }
    }
}
