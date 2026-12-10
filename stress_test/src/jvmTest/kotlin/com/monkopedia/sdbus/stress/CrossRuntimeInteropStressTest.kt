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
package com.monkopedia.sdbus.stress

import com.monkopedia.sdbus.InterfaceName
import com.monkopedia.sdbus.MethodName
import com.monkopedia.sdbus.ObjectPath
import com.monkopedia.sdbus.ServiceName
import com.monkopedia.sdbus.callMethod
import com.monkopedia.sdbus.callMethodAsync
import com.monkopedia.sdbus.createDirectBusConnection
import com.monkopedia.sdbus.createProxy
import com.monkopedia.sdbus.interop.assertNativePeerPassed
import com.monkopedia.sdbus.interop.drainedPeerOutput
import com.monkopedia.sdbus.interop.installNullSafeSaslCollatorWorkaround
import com.monkopedia.sdbus.interop.nativePeerFilter
import com.monkopedia.sdbus.interop.nativeTestBinaryPath
import com.monkopedia.sdbus.interop.retryCall
import com.monkopedia.sdbus.interop.waitForSocket
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusMemberName
import org.freedesktop.dbus.connections.impl.DirectConnectionBuilder
import org.freedesktop.dbus.connections.transports.TransportBuilder
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.interfaces.DBusInterface
import org.junit.AfterClass
import org.junit.Assume.assumeTrue

class CrossRuntimeInteropStressTest {
    @Test
    fun jvmClientInvokesNativePeerRepeatedly() {
        runRepeatedCase("jvm-client-increment") { iteration ->
            runJvmToNativeIncrementCase(iteration)
        }
    }

    @Test
    fun nativeClientInvokesJvmPeerRepeatedly() {
        runRepeatedCase("native-client-increment", reverse = true) { iteration ->
            runNativeToJvmIncrementCase(iteration)
        }
    }

    @Test
    fun jvmClientTimesOutAgainstSlowNativePeerRepeatedly() {
        runRepeatedCase("jvm-client-timeout") { iteration ->
            runJvmToNativeIncrementCase(
                iteration = iteration,
                callTimeoutMs = 100,
                serverDelayMs = 700,
                expectedFailureContains = "time"
            )
        }
    }

    @Test
    fun nativeClientTimesOutAgainstSlowJvmPeerRepeatedly() {
        runRepeatedCase("native-client-timeout", reverse = true) { iteration ->
            runNativeToJvmIncrementCase(
                iteration = iteration,
                serverDelayMs = 700,
                callTimeoutMs = 100,
                expectedNativeFailureContains = "time"
            )
        }
    }

    @Test
    fun jvmClientCancelsAsyncCallBeforeReplyRepeatedly() {
        runRepeatedCase("jvm-client-cancel-before") { iteration ->
            runJvmToNativeCancellationCase(
                iteration = iteration,
                cancelAfterMs = 50
            )
        }
    }

    @Test
    fun jvmClientCancelsAsyncCallDuringReplyRepeatedly() {
        runRepeatedCase("jvm-client-cancel-during") { iteration ->
            runJvmToNativeCancellationCase(
                iteration = iteration,
                cancelAfterMs = 700
            )
        }
    }

    @Test
    fun jvmClientObservesNativeErrorRepeatedly() {
        runRepeatedCase("jvm-client-error") { iteration ->
            val errorMessage = "StressNativeError-$iteration"
            runJvmToNativeIncrementCase(
                iteration = iteration,
                serverFailMessage = errorMessage,
                expectedFailureContains = errorMessage
            )
        }
    }

    @Test
    fun nativeClientObservesJvmErrorRepeatedly() {
        runRepeatedCase("native-client-error", reverse = true) { iteration ->
            val errorMessage = "StressJvmError-$iteration"
            runNativeToJvmIncrementCase(
                iteration = iteration,
                serverFailMessage = errorMessage,
                expectedNativeFailureContains = errorMessage
            )
        }
    }

    @Test
    fun jvmClientFailsWhenNativePeerDropsInFlightRepeatedly() {
        runRepeatedCase("jvm-client-drop") { iteration ->
            runJvmToNativeDropInFlightCase(iteration)
        }
    }

    @Test
    fun nativeClientFailsWhenJvmPeerDropsInFlightRepeatedly() {
        runRepeatedCase("native-client-drop", reverse = true) { iteration ->
            runNativeToJvmIncrementCase(
                iteration = iteration,
                serverDelayMs = 5_000,
                callTimeoutMs = 5_000,
                expectNativeFailure = true,
                dropConnectionAfterMs = 150
            )
        }
    }

    /**
     * Runs [block] [repeatCount] times if this case is selected. Every gate is an assumption, not an
     * early return, so an unselected case reports SKIPPED rather than a pass it never earned (#271);
     * [assertCaseFilterRanACase] then fails the class if a case filter left nothing to run.
     */
    private fun runRepeatedCase(
        caseName: String,
        reverse: Boolean = false,
        block: (iteration: Int) -> Unit
    ) {
        val filter = caseFilter()
        assumeTrue(
            "$STRESS_CASE_FILTER_PROP=\"$filter\" does not select $caseName.",
            filter.isEmpty() || caseName.contains(filter, ignoreCase = true)
        )
        casesMatchingFilter += caseName
        assumeTrue(
            "$CROSS_RUNTIME_ENABLED_PROP is not \"true\": stress cases run only in the " +
                ":stress_test:jvmInteropStressTest task.",
            System.getProperty(CROSS_RUNTIME_ENABLED_PROP) == "true"
        )
        if (reverse) {
            assumeTrue(
                "$CROSS_RUNTIME_REVERSE_ENABLED_PROP is not \"true\": the reverse (native " +
                    "client -> JVM peer) direction is selected separately.",
                System.getProperty(CROSS_RUNTIME_REVERSE_ENABLED_PROP) == "true"
            )
        }
        casesRun += caseName
        repeat(repeatCount()) { index ->
            block(index + 1)
        }
    }

    private fun runJvmToNativeIncrementCase(
        iteration: Int,
        callTimeoutMs: Long = 5_000L,
        serverDelayMs: Long = 0L,
        serverFailMessage: String? = null,
        expectedFailureContains: String? = null
    ) {
        val kexe = nativeTestBinaryPath()
        assertTrue(Files.isExecutable(kexe), "Native test binary not found: $kexe")
        val socketPath = Files.createTempFile("kdbus-stress-jvm-native-$iteration-", ".sock")
        Files.deleteIfExists(socketPath)

        val interfaceName = PHASE3_INTERFACE
        val methodName = INCREMENT_METHOD
        val objectPath = PHASE3_OBJECT_PATH
        val expectedArg = 50 + iteration
        val nativeOutput = ByteArrayOutputStream()
        val peerTest = "jvmClientCanInvokeIncrementOverDirectBus"
        val process = ProcessBuilder(
            kexe.toString(),
            "--ktest_logger=TEAMCITY",
            nativePeerFilter(peerTest)
        ).also { builder ->
            builder.environment()["KDBUS_NATIVE_INTEROP_ROLE"] = "server"
            builder.environment()["KDBUS_INTEROP_SOCKET"] = socketPath.toString()
            builder.environment()["KDBUS_INTEROP_INTERFACE"] = interfaceName
            builder.environment()["KDBUS_INTEROP_METHOD"] = methodName
            builder.environment()["KDBUS_INTEROP_OBJECT_PATH"] = objectPath
            builder.environment()["KDBUS_INTEROP_EXPECTED_ARG"] = expectedArg.toString()
            if (serverDelayMs > 0) {
                builder.environment()["KDBUS_INTEROP_DELAY_MS"] = serverDelayMs.toString()
            }
            serverFailMessage?.let { message ->
                builder.environment()["KDBUS_INTEROP_FAIL_MESSAGE"] = message
            }
            builder.redirectErrorStream(true)
        }.start()
        val outputPump = thread(start = true, isDaemon = true, name = "stress-native-output") {
            process.inputStream.use { input -> input.copyTo(nativeOutput) }
        }

        try {
            assertTrue(
                waitForSocket(socketPath, timeoutMillis()),
                "Socket not ready: $socketPath"
            )

            val connection = createDirectBusConnection("unix:path=$socketPath")
            val proxy = createProxy(
                connection,
                ServiceName(""),
                ObjectPath(objectPath),
                runEventLoopThread = false
            )
            try {
                fun invokeIncrement(): Int = proxy.callMethod<Int>(
                    InterfaceName(interfaceName),
                    MethodName(methodName)
                ) {
                    timeout = callTimeoutMs.milliseconds
                    call(expectedArg)
                }

                if (expectedFailureContains != null) {
                    val failure = callSkippingUnknownObjectErrors(timeoutMillis()) {
                        invokeIncrement()
                    }.exceptionOrNull()
                    assertTrue(failure != null, "Expected call failure from native peer")
                    val message = failure.message ?: failure.toString()
                    assertTrue(
                        message.contains(expectedFailureContains, ignoreCase = true),
                        "Expected failure containing '$expectedFailureContains' but was '$message'"
                    )
                } else {
                    val result = retryCall(timeoutMillis()) { invokeIncrement() }
                    assertEquals(expectedArg + 1, result)
                }
            } finally {
                proxy.release()
                connection.release()
            }

            assertTrue(
                process.waitFor(timeoutSeconds(), TimeUnit.SECONDS),
                "Native peer did not exit in time. Output:\n" +
                    nativeOutput.toString(Charsets.UTF_8)
            )
            val nativeLog = drainedPeerOutput(outputPump, nativeOutput)
            assertNativePeerPassed(process, nativeLog, peerTest)
        } finally {
            process.destroyForcibly()
            outputPump.join(1_000)
            Files.deleteIfExists(socketPath)
        }
    }

    private fun runJvmToNativeDropInFlightCase(iteration: Int) {
        val kexe = nativeTestBinaryPath()
        assertTrue(Files.isExecutable(kexe), "Native test binary not found: $kexe")
        val socketPath = Files.createTempFile("kdbus-stress-jvm-drop-$iteration-", ".sock")
        Files.deleteIfExists(socketPath)

        val interfaceName = PHASE3_INTERFACE
        val methodName = INCREMENT_METHOD
        val objectPath = PHASE3_OBJECT_PATH
        val expectedArg = 300 + iteration
        val nativeOutput = ByteArrayOutputStream()
        val peerTest = "jvmClientCanInvokeIncrementOverDirectBus"
        val process = ProcessBuilder(
            kexe.toString(),
            "--ktest_logger=TEAMCITY",
            nativePeerFilter(peerTest)
        ).also { builder ->
            builder.environment()["KDBUS_NATIVE_INTEROP_ROLE"] = "server"
            builder.environment()["KDBUS_INTEROP_SOCKET"] = socketPath.toString()
            builder.environment()["KDBUS_INTEROP_INTERFACE"] = interfaceName
            builder.environment()["KDBUS_INTEROP_METHOD"] = methodName
            builder.environment()["KDBUS_INTEROP_OBJECT_PATH"] = objectPath
            builder.environment()["KDBUS_INTEROP_EXPECTED_ARG"] = expectedArg.toString()
            builder.environment()["KDBUS_INTEROP_DELAY_MS"] = "5000"
            builder.redirectErrorStream(true)
        }.start()
        val outputPump = thread(start = true, isDaemon = true, name = "stress-native-output") {
            process.inputStream.use { input -> input.copyTo(nativeOutput) }
        }

        try {
            assertTrue(
                waitForSocket(socketPath, timeoutMillis()),
                "Socket not ready: $socketPath"
            )

            val connection = createDirectBusConnection("unix:path=$socketPath")
            val proxy = createProxy(
                connection,
                ServiceName(""),
                ObjectPath(objectPath),
                runEventLoopThread = false
            )
            try {
                val killer = thread(start = true, isDaemon = true, name = "stress-native-killer") {
                    Thread.sleep(150)
                    process.destroyForcibly()
                }
                val failure = runCatching {
                    proxy.callMethod<Int>(
                        InterfaceName(interfaceName),
                        MethodName(methodName)
                    ) {
                        timeout = 5_000.milliseconds
                        call(expectedArg)
                    }
                }.exceptionOrNull()
                killer.join(1_000)
                assertTrue(
                    failure != null,
                    "Expected call failure when native peer drops in-flight"
                )
                // No assertNativePeerPassed here, unlike the other cases: this case SIGKILLs the
                // peer mid-reply on purpose, so it neither finishes its test nor exits 0. What is
                // under test is the JVM client's reaction to the drop, asserted just above.
            } finally {
                proxy.release()
                connection.release()
            }
        } finally {
            process.destroyForcibly()
            outputPump.join(1_000)
            Files.deleteIfExists(socketPath)
        }
    }

    private fun runJvmToNativeCancellationCase(iteration: Int, cancelAfterMs: Long) {
        val kexe = nativeTestBinaryPath()
        assertTrue(Files.isExecutable(kexe), "Native test binary not found: $kexe")
        val socketPath = Files.createTempFile("kdbus-stress-jvm-cancel-$iteration-", ".sock")
        Files.deleteIfExists(socketPath)

        val interfaceName = PHASE3_INTERFACE
        val methodName = INCREMENT_METHOD
        val objectPath = PHASE3_OBJECT_PATH
        val expectedArg = 400 + iteration
        val recoveryArg = expectedArg + 1
        val nativeOutput = ByteArrayOutputStream()
        val peerTest = "jvmClientCanInvokeIncrementOverDirectBus"
        val process = ProcessBuilder(
            kexe.toString(),
            "--ktest_logger=TEAMCITY",
            nativePeerFilter(peerTest)
        ).also { builder ->
            builder.environment()["KDBUS_NATIVE_INTEROP_ROLE"] = "server"
            builder.environment()["KDBUS_INTEROP_SOCKET"] = socketPath.toString()
            builder.environment()["KDBUS_INTEROP_INTERFACE"] = interfaceName
            builder.environment()["KDBUS_INTEROP_METHOD"] = methodName
            builder.environment()["KDBUS_INTEROP_OBJECT_PATH"] = objectPath
            builder.environment()["KDBUS_INTEROP_EXPECTED_ARG"] = expectedArg.toString()
            builder.environment()["KDBUS_INTEROP_EXPECT_CALL_COUNT"] = "2"
            builder.environment()["KDBUS_INTEROP_DELAY_MS"] = "1200"
            builder.redirectErrorStream(true)
        }.start()
        val outputPump = thread(start = true, isDaemon = true, name = "stress-native-output") {
            process.inputStream.use { input -> input.copyTo(nativeOutput) }
        }

        try {
            assertTrue(
                waitForSocket(socketPath, timeoutMillis()),
                "Socket not ready: $socketPath"
            )

            val connection = createDirectBusConnection("unix:path=$socketPath")
            val proxy = createProxy(
                connection,
                ServiceName(""),
                ObjectPath(objectPath),
                runEventLoopThread = false
            )
            try {
                val cancellationFailure = runCatching {
                    callSkippingUnknownObjectErrors(timeoutMillis()) {
                        runBlocking {
                            withTimeout(cancelAfterMs) {
                                proxy.callMethodAsync<Int>(
                                    InterfaceName(interfaceName),
                                    MethodName(methodName)
                                ) {
                                    timeout = 5_000.milliseconds
                                    call(expectedArg)
                                }
                            }
                        }
                    }.getOrThrow()
                }.exceptionOrNull()
                assertTrue(
                    cancellationFailure is TimeoutCancellationException,
                    "Expected TimeoutCancellationException but was $cancellationFailure"
                )

                val recovery = retryCall(timeoutMillis()) {
                    proxy.callMethod<Int>(
                        InterfaceName(interfaceName),
                        MethodName(methodName)
                    ) {
                        timeout = 5_000.milliseconds
                        call(recoveryArg)
                    }
                }
                assertEquals(recoveryArg + 1, recovery)
            } finally {
                proxy.release()
                connection.release()
            }

            assertTrue(
                process.waitFor(timeoutSeconds(), TimeUnit.SECONDS),
                "Native peer did not exit in time. Output:\n" +
                    nativeOutput.toString(Charsets.UTF_8)
            )
            val nativeLog = drainedPeerOutput(outputPump, nativeOutput)
            assertNativePeerPassed(process, nativeLog, peerTest)
        } finally {
            process.destroyForcibly()
            outputPump.join(1_000)
            Files.deleteIfExists(socketPath)
        }
    }

    private fun runNativeToJvmIncrementCase(
        iteration: Int,
        serverDelayMs: Long = 0L,
        serverFailMessage: String? = null,
        callTimeoutMs: Long = 5_000L,
        expectNativeFailure: Boolean = false,
        expectedNativeFailureContains: String? = null,
        dropConnectionAfterMs: Long? = null
    ) {
        val kexe = nativeTestBinaryPath()
        assertTrue(Files.isExecutable(kexe), "Native test binary not found: $kexe")
        val socketPath = Files.createTempFile("kdbus-stress-native-jvm-$iteration-", ".sock")
        Files.deleteIfExists(socketPath)

        val interfaceName = PHASE3_INTERFACE
        val methodName = INCREMENT_METHOD
        val objectPath = PHASE3_OBJECT_PATH
        val expectedArg = 100 + iteration
        val observedArg = AtomicInteger(Int.MIN_VALUE)
        val invoked = CountDownLatch(1)
        val guid = UUID.randomUUID().toString().replace("-", "")
        val restoreSaslCollator = installNullSafeSaslCollatorWorkaround()

        val builder = DirectConnectionBuilder
            .forAddress("unix:path=$socketPath,guid=$guid,listen=true")
        builder.transportConfig()
            .configureSasl()
            .withAuthMode(TransportBuilder.SaslAuthMode.AUTH_ANONYMOUS)
            .back()
            .back()
        val connection = builder.build()
        val connectionAddress = connection.address.toString().replace(",listen=true", "")
        connection.exportObject(
            objectPath,
            Phase3ServerObject(
                path = objectPath,
                observedArg = observedArg,
                invoked = invoked,
                delayMs = serverDelayMs,
                failMessage = serverFailMessage
            )
        )
        val listenFailure = AtomicReference<Throwable?>(null)
        val listenThread = thread(
            start = true,
            isDaemon = true,
            name = "stress-jvm-direct-listen"
        ) {
            runCatching { connection.listen() }
                .onFailure(listenFailure::set)
        }
        fun listenFailureDetails(): String = listenFailure.get()?.stackTraceToString() ?: "none"

        val nativeOutput = ByteArrayOutputStream()
        var process: Process? = null
        var outputPump: Thread? = null

        try {
            assertTrue(
                waitForSocket(socketPath, timeoutMillis()),
                "Socket not ready: $socketPath"
            )
            val peerTest = "nativeClientCanInvokeIncrementOverDirectBus"
            val launchedProcess = ProcessBuilder(
                kexe.toString(),
                "--ktest_logger=TEAMCITY",
                nativePeerFilter(peerTest)
            ).also { procBuilder ->
                procBuilder.environment()["KDBUS_NATIVE_INTEROP_ROLE"] = "client"
                procBuilder.environment()["KDBUS_INTEROP_SOCKET"] = socketPath.toString()
                procBuilder.environment()["KDBUS_INTEROP_INTERFACE"] = interfaceName
                procBuilder.environment()["KDBUS_INTEROP_METHOD"] = methodName
                procBuilder.environment()["KDBUS_INTEROP_OBJECT_PATH"] = objectPath
                procBuilder.environment()["KDBUS_INTEROP_EXPECTED_ARG"] = expectedArg.toString()
                procBuilder.environment()["KDBUS_INTEROP_TIMEOUT_MS"] = callTimeoutMs.toString()
                val shouldExpectFailure = expectNativeFailure ||
                    expectedNativeFailureContains != null
                if (shouldExpectFailure) {
                    procBuilder.environment()["KDBUS_INTEROP_EXPECT_ERROR"] = "true"
                    expectedNativeFailureContains?.let { contains ->
                        procBuilder.environment()["KDBUS_INTEROP_EXPECT_ERROR_CONTAINS"] = contains
                    }
                }
                procBuilder.environment()["KDBUS_INTEROP_CONNECT_FD"] = "true"
                procBuilder.environment()["KDBUS_INTEROP_USE_ANONYMOUS_AUTH"] = "true"
                procBuilder.redirectErrorStream(true)
            }.start()
            process = launchedProcess
            val pump = thread(start = true, isDaemon = true, name = "stress-native-output") {
                launchedProcess.inputStream.use { input -> input.copyTo(nativeOutput) }
            }
            outputPump = pump
            dropConnectionAfterMs?.let { delayMs ->
                Thread.sleep(delayMs)
                runCatching { connection.disconnect() }
            }

            assertTrue(
                launchedProcess.waitFor(timeoutSeconds(), TimeUnit.SECONDS),
                "Native client did not exit in time for address '$connectionAddress'. " +
                    "Listen failure:\n${listenFailureDetails()}\nOutput:\n" +
                    nativeOutput.toString(Charsets.UTF_8)
            )
            val nativeLog = drainedPeerOutput(pump, nativeOutput)
            assertNativePeerPassed(
                launchedProcess,
                nativeLog,
                peerTest,
                "Address '$connectionAddress'. Listen failure:\n${listenFailureDetails()}"
            )
            val shouldExpectFailure = expectNativeFailure || expectedNativeFailureContains != null
            if (!shouldExpectFailure) {
                assertTrue(
                    invoked.await(timeoutSeconds(), TimeUnit.SECONDS),
                    "JVM server did not observe native invocation " +
                        "for address '$connectionAddress'. " +
                        "Listen failure:\n${listenFailureDetails()}\nOutput:\n$nativeLog"
                )
                assertEquals(expectedArg, observedArg.get())
            }
        } finally {
            process?.destroyForcibly()
            outputPump?.join(1_000)
            runCatching { connection.disconnect() }
            listenThread.join(1_000)
            restoreSaslCollator()
            Files.deleteIfExists(socketPath)
        }
    }

    private fun repeatCount(): Int =
        System.getProperty(STRESS_REPEAT_PROP)?.toIntOrNull()?.coerceAtLeast(1) ?: 25

    private fun timeoutMillis(): Long =
        System.getProperty(STRESS_TIMEOUT_MS_PROP)?.toLongOrNull()?.coerceAtLeast(1_000L)
            ?: 30_000L

    private fun timeoutSeconds(): Long = (timeoutMillis() / 1_000L).coerceAtLeast(5L)

    private fun <T> callSkippingUnknownObjectErrors(timeoutMillis: Long, call: () -> T): Result<T> {
        val start = System.currentTimeMillis()
        var lastUnknownObject: Throwable? = null
        while (System.currentTimeMillis() - start < timeoutMillis) {
            val result = runCatching(call)
            if (result.isSuccess) return result
            val failure = result.exceptionOrNull()
            if (!isUnknownObjectFailure(failure)) {
                return Result.failure(
                    failure ?: AssertionError("Call failed without throwable")
                )
            }
            lastUnknownObject = failure
            Thread.sleep(50)
        }
        return Result.failure(
            AssertionError("Timed out waiting for native object registration", lastUnknownObject)
        )
    }

    private fun isUnknownObjectFailure(failure: Throwable?): Boolean {
        val message = failure?.message ?: return false
        return message.contains("Unknown object", ignoreCase = true)
    }

    @DBusInterfaceName(PHASE3_INTERFACE)
    interface Phase3ServerInterface : DBusInterface {
        @DBusMemberName(INCREMENT_METHOD)
        fun increment(value: Int): Int
    }

    class Phase3ServerObject(
        private val path: String,
        private val observedArg: AtomicInteger,
        private val invoked: CountDownLatch,
        private val delayMs: Long = 0L,
        private val failMessage: String? = null
    ) : Phase3ServerInterface {
        override fun increment(value: Int): Int {
            observedArg.set(value)
            invoked.countDown()
            if (delayMs > 0) Thread.sleep(delayMs)
            failMessage?.let { message -> throw DBusExecutionException(message) }
            return value + 1
        }

        override fun getObjectPath(): String = path
    }

    companion object {
        private const val CROSS_RUNTIME_ENABLED_PROP = "kdbus.crossRuntimeInterop.enabled"
        private const val CROSS_RUNTIME_REVERSE_ENABLED_PROP =
            "kdbus.crossRuntimeInterop.reverse.enabled"
        private const val STRESS_REPEAT_PROP = "kdbus.stress.repeat"
        private const val STRESS_TIMEOUT_MS_PROP = "kdbus.stress.timeout.ms"
        private const val STRESS_CASE_FILTER_PROP = "kdbus.stress.caseFilter"

        private const val PHASE3_INTERFACE = "org.monkopedia.sdbus.phase3"
        private const val PHASE3_OBJECT_PATH = "/org/monkopedia/sdbus/phase3/Object"
        private const val INCREMENT_METHOD = "Increment"

        /** Cases whose id matched the case filter, and the subset that then actually ran. */
        private val casesMatchingFilter = mutableListOf<String>()
        private val casesRun = mutableListOf<String>()

        private fun caseFilter(): String =
            System.getProperty(STRESS_CASE_FILTER_PROP)?.trim().orEmpty()

        /**
         * A case filter is how each stress-matrix row picks its case, so one that runs nothing — a
         * typo or a renamed case id, or a reverse case with the reverse direction off — must fail
         * the row instead of letting it report every case green (#271).
         */
        @AfterClass
        @JvmStatic
        fun assertCaseFilterRanACase() {
            val filter = caseFilter()
            if (filter.isEmpty()) return
            assertTrue(
                casesMatchingFilter.isNotEmpty(),
                "$STRESS_CASE_FILTER_PROP=\"$filter\" matched no case, so this run exercised nothing."
            )
            assertTrue(
                casesRun.isNotEmpty(),
                "$STRESS_CASE_FILTER_PROP=\"$filter\" matched $casesMatchingFilter, but every " +
                    "one was skipped (see the skip reasons), so this run exercised nothing."
            )
        }
    }
}
