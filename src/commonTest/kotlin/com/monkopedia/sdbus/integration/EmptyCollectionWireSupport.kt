package com.monkopedia.sdbus.integration

/**
 * Per-backend capabilities for [EmptyCollectionWireTest].
 *
 * The native (sd-bus) backend keeps the real wire signature on a received message, so an empty
 * collection can be peeked back as e.g. `as` / `a{sv}`. The JVM backend's `Message.peekType`
 * infers the signature from the decoded Kotlin value rather than from the wire, so peeking an
 * empty collection can only ever report the bare container (`a` / `a{}`). The send-side
 * declared-signature fix (so the daemon does not drop the connection) and the round-trip back to
 * an empty collection are exercised on both backends regardless.
 *
 * Provenance: added under #26 (PR #55) against the since-retired dbus-java backend. **PENDING,
 * not a recorded decision**: nobody has ruled whether the JVM result is a permanent
 * limitation or a gap to close, and no issue tracks it. It is not inherent to the wire format --
 * the owned JVM wire backend (epic #93) receives the body's SIGNATURE header and could report it
 * -- and it still diverges there: flipping the JVM actual to `true` fails all six empty-signal-body
 * cases (`a` for `as`, `a{}` for `a{sv}`, ...), re-measured 2026-12. Whoever decides flips the JVM
 * actual or records the limitation here.
 */
internal expect object EmptyCollectionWireSupport {
    /** True when peeking a received empty collection reports its full element signature. */
    val preservesWireSignatureForEmptyCollections: Boolean
}
