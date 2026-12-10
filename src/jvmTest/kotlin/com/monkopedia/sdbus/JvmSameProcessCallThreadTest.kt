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

import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.runBlocking

/**
 * Regression for #233: a same-process method call with no deadline (the high-level invoker's
 * [Duration.INFINITE] default, or `MethodCall.send(Duration.INFINITE)`) must dispatch on the
 * calling thread, not start a watchdog thread per call to wait forever. Measured before the fix:
 * exactly 1 thread started per call and ~15x the latency of the inline path.
 *
 * The instrument is the JVM-wide started-thread counter, so it is two-sided: the control below
 * proves it registers a thread started on this test's thread, and the handler hit-count / thread
 * identity prove the calls under measurement really ran the in-process handler.
 */
class JvmSameProcessCallThreadTest {
    private val threads = ManagementFactory.getThreadMXBean()

    private inline fun threadsStartedBy(block: () -> Unit): Long {
        val before = threads.totalStartedThreadCount
        block()
        return threads.totalStartedThreadCount - before
    }

    @Test
    fun sameProcessCallsWithNoDeadlineStartNoThreads() = runBlocking {
        val id = Random.nextInt(100_000, 999_999)
        val service = ServiceName("com.monkopedia.sdbus.thr$id")
        val path = ObjectPath("/com/monkopedia/sdbus/thr$id")
        val iface = InterfaceName("com.monkopedia.sdbus.thr$id.Iface")
        val hits = AtomicInteger()
        val handlerThread = AtomicReference<Thread?>()

        val server = createBusConnection(service)
        val client = createBusConnection()
        val obj = createObject(server, path)
        val reg = obj.addVTable(iface) {
            method(MethodName("Echo")) {
                call { x: Int ->
                    hits.incrementAndGet()
                    handlerThread.set(Thread.currentThread())
                    x + 1
                }
            }
        }
        server.startEventLoop()
        val proxy = createProxy(client, service, path)
        val calls = 200
        try {
            // Warm up, so lazily-started infrastructure threads are not charged to the loops.
            repeat(10) { proxy.callMethod<Int>(iface, MethodName("Echo")) { call(1) } }

            // Control: the instrument sees threads started from this thread.
            val control = threadsStartedBy { repeat(calls) { Thread {}.apply { start() }.join() } }
            assertTrue(control >= calls, "instrument blind: saw $control of $calls threads")

            hits.set(0)
            val highLevel = threadsStartedBy {
                repeat(calls) {
                    assertEquals(2, proxy.callMethod<Int>(iface, MethodName("Echo")) { call(1) })
                }
            }
            assertEquals(calls, hits.get(), "high-level calls did not all reach the handler")
            assertSame(Thread.currentThread(), handlerThread.get())
            assertTrue(
                highLevel < calls / 10,
                "default-timeout same-process calls started $highLevel threads for $calls calls"
            )

            hits.set(0)
            handlerThread.set(null)
            val rawSend = threadsStartedBy {
                repeat(calls) {
                    val call = proxy.createMethodCall(iface, MethodName("Echo"))
                    call.append(1)
                    call.send(Duration.INFINITE)
                }
            }
            assertEquals(calls, hits.get(), "MethodCall.send calls did not all reach the handler")
            assertSame(Thread.currentThread(), handlerThread.get())
            assertTrue(
                rawSend < calls / 10,
                "MethodCall.send(INFINITE) started $rawSend threads for $calls calls"
            )
        } finally {
            reg.release()
            proxy.release()
            obj.release()
            server.stopEventLoop()
            client.release()
            server.release()
        }
    }
}
