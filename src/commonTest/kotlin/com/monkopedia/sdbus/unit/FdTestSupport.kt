package com.monkopedia.sdbus.unit

internal expect object FdTestSupport {
    /**
     * Aborts the calling test unless [com.monkopedia.sdbus.UnixFd] owns the descriptors it wraps —
     * `dup(2)` on construction, `close(2)` on release — which is the only contract the UnixFd
     * suites assert. Native always provides it. On JVM it needs junixsocket's native support, and
     * without it the test is reported as skipped (or failed, where CI requires the support), never
     * as a pass (#245).
     */
    fun requireFdOwnershipSemantics()
    fun createPipePair(): Pair<Int, Int>
    fun closeFd(fd: Int): Int
}
