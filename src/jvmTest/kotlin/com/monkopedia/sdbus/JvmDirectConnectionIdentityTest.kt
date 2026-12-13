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
import kotlin.test.assertNotEquals

/**
 * A brokerless DIRECT connection has no daemon to hand it a unique name, and the JVM backend used
 * to substitute one shared constant (`":jvm-wire"`) for every such connection. Since the in-process
 * dispatch table is keyed by that name, two direct connections in one JVM shared an identity and
 * objects they exported at the same path clobbered each other. Parity item from #141.
 */
class JvmDirectConnectionIdentityTest {

    @Test
    fun twoDirectConnectionsHaveDistinctUniqueNames() {
        DirectPeer().use { first ->
            DirectPeer().use { second ->
                val a = createDirectBusConnection(first.address)
                val b = createDirectBusConnection(second.address)
                try {
                    assertNotEquals(b.uniqueName, a.uniqueName)
                } finally {
                    a.release()
                    b.release()
                }
            }
        }
    }

    @Test
    fun objectsOnTwoDirectConnectionsDoNotClobberEachOther() {
        val path = ObjectPath("/com/monkopedia/sdbus/direct")
        val iface = InterfaceName("com.monkopedia.sdbus.direct.Iface")
        val whoAmI = MethodName("WhoAmI")

        DirectPeer().use { first ->
            DirectPeer().use { second ->
                val a = createDirectBusConnection(first.address)
                val b = createDirectBusConnection(second.address)
                val objA = createObject(a, path)
                val objB = createObject(b, path)
                val regA = objA.addVTable(iface) {
                    method(whoAmI) { call<String> { "a" } }
                }
                val regB = objB.addVTable(iface) {
                    method(whoAmI) { call<String> { "b" } }
                }
                val proxyA = createProxy(a, ServiceName(a.uniqueName.value), path)
                val proxyB = createProxy(b, ServiceName(b.uniqueName.value), path)

                try {
                    // Each connection must reach its OWN object; before the fix both registered
                    // under ":jvm-wire", so the second export overwrote the first and both proxies
                    // answered "b".
                    assertEquals("a", proxyA.callMethod<String>(iface, whoAmI) { call() })
                    assertEquals("b", proxyB.callMethod<String>(iface, whoAmI) { call() })
                } finally {
                    proxyA.release()
                    proxyB.release()
                    regA.release()
                    regB.release()
                    objA.release()
                    objB.release()
                    a.release()
                    b.release()
                }
            }
        }
    }
}
