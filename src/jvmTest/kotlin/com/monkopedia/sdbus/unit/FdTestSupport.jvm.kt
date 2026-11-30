package com.monkopedia.sdbus.unit

import com.monkopedia.sdbus.JvmUnixFdSupport
import org.junit.AssumptionViolatedException

/**
 * Environment variable that turns the "junixsocket has no native support here" skip into a hard
 * failure. Set by the CI job that runs the JVM tests: junixsocket ships native binaries for every
 * platform this project builds on, so its absence there is a dependency regression, not an
 * environment quirk. Declared as a `jvmTest` input in the root build so toggling it re-runs (#188).
 */
internal const val FD_SUPPORT_REQUIRED_ENV = "SDBUS_REQUIRE_FD_SUPPORT"

internal actual object FdTestSupport {
    actual fun requireFdOwnershipSemantics() {
        if (JvmUnixFdSupport.supportsFdDuplicationSemantics) return
        val reason = "junixsocket's native fd support is unavailable on this platform, so " +
            "UnixFd's dup-on-construct / close-on-release contract cannot be exercised."
        check(System.getenv(FD_SUPPORT_REQUIRED_ENV) == null) {
            "$FD_SUPPORT_REQUIRED_ENV is set but $reason"
        }
        throw AssumptionViolatedException(reason)
    }

    actual fun createPipePair(): Pair<Int, Int> = checkNotNull(JvmUnixFdSupport.createPipePair()) {
        "could not create a pipe pair despite junixsocket native support"
    }

    actual fun closeFd(fd: Int): Int = if (JvmUnixFdSupport.closeFd(fd)) 0 else -1
}
