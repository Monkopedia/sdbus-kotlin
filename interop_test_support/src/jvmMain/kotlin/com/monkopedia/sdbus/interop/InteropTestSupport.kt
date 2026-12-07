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
package com.monkopedia.sdbus.interop

import java.io.ByteArrayOutputStream
import java.lang.reflect.Field
import java.nio.file.Files
import java.nio.file.Path
import java.text.CollationKey
import java.text.Collator
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Helpers shared by `:cross_test`'s CrossRuntimeInteropSmokeTest and `:stress_test`'s
// CrossRuntimeInteropStressTest. Both suites spawn the same native peer binary
// (`:cross_test`'s linuxX64 test executable) and must enforce the same contract on it, so the
// assertions live here once rather than as two copies that could drift apart (#243).

/**
 * How long to wait for the output-pump thread after the peer exits. Its capture is what
 * [assertNativePeerPassed] reads, so a snapshot taken while the pipe is still draining could
 * report "never ran" for a peer that ran fine.
 */
const val PUMP_DRAIN_MILLIS = 5_000L

/**
 * Waits for the output pump to finish draining and returns everything the peer printed.
 *
 * An incomplete drain must report itself: [assertNativePeerPassed] reads this text, so a
 * truncated snapshot would otherwise surface as "never ran <case>", pointing at a rename that
 * did not happen. The peer has already exited and spawns no children, so the pipe is at EOF and
 * this returns in microseconds.
 */
fun drainedPeerOutput(pump: Thread, sink: ByteArrayOutputStream): String {
    pump.join(PUMP_DRAIN_MILLIS)
    val output = sink.toString(Charsets.UTF_8)
    assertFalse(
        pump.isAlive,
        "Native peer output was still draining after ${PUMP_DRAIN_MILLIS}ms, so the capture " +
            "below is incomplete and cannot be asserted on:\n$output"
    )
    return output
}

/**
 * The `--ktest_gradle_filter` that selects the single `NativeInteropPeerTest` case a spawned
 * peer should run. Built from the same [peerTest] string [assertNativePeerPassed] looks for in
 * the peer's output, so the filter and the assertion cannot drift apart.
 *
 * The pattern ends at the case name, with no trailing wildcard, so a case whose name merely
 * *extends* [peerTest] (`fooWithBar` for `foo`) is not selected alongside it. The leading
 * wildcard only absorbs the package.
 */
fun nativePeerFilter(peerTest: String) = "--ktest_gradle_filter=*NativeInteropPeerTest.$peerTest"

/**
 * Fails this case unless the spawned native peer actually ran [peerTest] and reported it as
 * passing. Three things have to hold, and the exit code on its own establishes none of them:
 *
 * - **It reported no failed test.** The `##teamcity[testFailed …]` line carries the native-side
 *   assertion message, which says far more than "exit code 1".
 * - **It ran [peerTest] at all.** A `--ktest_gradle_filter` that matches nothing runs zero tests
 *   and exits 0, so a rename on the native side would quietly empty this case out while leaving
 *   it green — the same trap #219 found in the ARM job's `--gtest_filter`.
 * - **It exited 0.** Only meaningful because the peers are no longer spawned with
 *   `--ktest_no_exit_code`: that flag suppressed the runner's failure exit status, so every
 *   `assertEquals(0, exitValue())` here was a tautology and every assertion the peer made was
 *   discarded (#183).
 */
fun assertNativePeerPassed(
    peer: Process,
    nativeLog: String,
    peerTest: String,
    details: String = ""
) {
    val context = buildString {
        if (details.isNotEmpty()) appendLine(details)
        append("Output:\n").append(nativeLog)
    }
    val failedMarker = "##teamcity[testFailed name='$peerTest'"
    val reportedFailure = nativeLog.lineSequence().firstOrNull { failedMarker in it }
    assertNull(
        reportedFailure,
        "Native peer reported '$peerTest' as failed: $reportedFailure\n$context"
    )
    assertTrue(
        nativeLog.contains("##teamcity[testFinished name='$peerTest'"),
        "Native peer never ran '$peerTest', so this case measured nothing — the filter " +
            "${nativePeerFilter(peerTest)} matched no test. Was it renamed in " +
            "NativeInteropPeerTest?\n$context"
    )
    assertEquals(0, peer.exitValue(), "Native peer '$peerTest' exited non-zero.\n$context")
}

fun nativeTestBinaryPath(): Path {
    val configured = System.getProperty("kdbus.nativeTestBinary")?.let(Path::of)
    val cwd = Path.of(System.getProperty("user.dir"))
    val candidates = buildList {
        if (configured != null) add(configured)
        add(cwd.resolve("build/bin/linuxX64/debugTest/test.kexe"))
        add(cwd.resolve("../build/bin/linuxX64/debugTest/test.kexe").normalize())
        add(cwd.resolve("../../build/bin/linuxX64/debugTest/test.kexe").normalize())
    }
    return candidates.firstOrNull { Files.isExecutable(it) } ?: candidates.first()
}

fun waitForSocket(path: Path, timeoutMillis: Long): Boolean {
    val start = System.currentTimeMillis()
    while (System.currentTimeMillis() - start < timeoutMillis) {
        if (Files.exists(path)) return true
        Thread.sleep(25)
    }
    return false
}

fun <T> retryCall(timeoutMillis: Long, call: () -> T): T {
    val start = System.currentTimeMillis()
    var lastError: Throwable? = null
    while (System.currentTimeMillis() - start < timeoutMillis) {
        val result = runCatching(call)
        if (result.isSuccess) return result.getOrThrow()
        lastError = result.exceptionOrNull()
        Thread.sleep(50)
    }
    throw AssertionError("Timed out waiting for native peer call to succeed", lastError)
}

/**
 * Swaps dbus-java's SASL collator for a null-safe one and returns the action that restores it.
 *
 * Temporary reflection workaround for dbus-java SASL null handling with sd-bus peers.
 * Upstream tracker: https://github.com/hypfvieh/dbus-java/issues/294
 */
fun installNullSafeSaslCollatorWorkaround(): () -> Unit {
    val saslClass = Class.forName("org.freedesktop.dbus.connections.SASL")
    val field = saslClass.getDeclaredField("COL").apply { isAccessible = true }
    val original = field.get(null) as Collator
    val nullSafe = object : Collator() {
        override fun compare(source: String?, target: String?): Int {
            // dbus-java should handle optional SASL fields without throwing;
            // accept nulls as equivalent in this test workaround.
            if (source == null || target == null) return 0
            return original.compare(source, target)
        }

        override fun getCollationKey(source: String?): CollationKey? =
            source?.let(original::getCollationKey)

        override fun hashCode(): Int = original.hashCode()
    }
    setStaticField(field, nullSafe)
    return { setStaticField(field, original) }
}

private fun setStaticField(field: Field, value: Any) {
    runCatching {
        field.set(null, value)
    }.onSuccess {
        return
    }

    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
    val unsafe = unsafeField.get(null)
    val base = unsafeClass
        .getMethod("staticFieldBase", Field::class.java)
        .invoke(unsafe, field)
    val offset = unsafeClass
        .getMethod("staticFieldOffset", Field::class.java)
        .invoke(unsafe, field) as Long
    unsafeClass
        .getMethod(
            "putObjectVolatile",
            Any::class.java,
            Long::class.javaPrimitiveType,
            Any::class.java
        )
        .invoke(unsafe, base, offset, value)
}
