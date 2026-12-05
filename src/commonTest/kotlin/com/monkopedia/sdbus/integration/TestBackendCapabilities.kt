package com.monkopedia.sdbus.integration

// Per-backend test capability flags. Convention (#230): every flag records its provenance -- the
// issue it encodes and whether it is FIXED (retained only as a regression lever), PENDING (an open
// bug or undecided divergence), or a PERMANENT limitation -- in its KDoc, and each actual names
// the same issue. A flag whose actuals are all `true` with no reason to keep it is deleted along
// with its unreachable branches, not left behind.

/**
 * Whether the active backend delivers a directed (unicast) signal — one with a `DESTINATION` set
 * via [com.monkopedia.sdbus.Signal.setDestination] — only to the targeted peer, and re-exposes the
 * destination header to the receiving handler.
 *
 * Both backends are `true` as of #137: native (sd-bus) always did, and the JVM wire backend now
 * threads the destination onto the outgoing wire message so the daemon unicast-routes it and the
 * recipient sees the `DESTINATION` header. The flag is retained so
 * [ExternalApiCoverageTest.directedSignal_isDeliveredOnlyToTargetedProxy] keeps a per-backend lever
 * (any backend that regressed to broadcast would flip its actual to `false` rather than silently
 * weaken the assertion).
 *
 * Provenance: #137 -- FIXED; retained deliberately as a regression lever.
 */
internal expect val backendDeliversDirectedSignalsUnicast: Boolean

/**
 * Whether a served object advertises `org.freedesktop.DBus.Deprecated` for an interface marked
 * deprecated via [com.monkopedia.sdbus.interfaceFlags].
 *
 * The same annotation on a *member* is served by both backends, so only the interface-level case
 * needs a lever. Measured by [VtableFlagIntrospectionTest].
 *
 * Provenance: #193 -- PENDING (open): the JVM backend reads no vtable `Flags`, so its `false` is
 * the gap #193 tracks, not an accepted limitation.
 */
internal expect val backendServesInterfaceLevelDeprecated: Boolean

/**
 * Whether a served object advertises `org.freedesktop.DBus.Property.EmitsChangedSignal` for a
 * property registered with a non-default
 * [com.monkopedia.sdbus.Flags.PropertyUpdateBehaviorFlags].
 *
 * Measured by [VtableFlagIntrospectionTest].
 *
 * Provenance: #193 -- PENDING (open), same gap as [backendServesInterfaceLevelDeprecated].
 */
internal expect val backendServesEmitsChangedSignal: Boolean

/**
 * Whether a served object advertises `org.freedesktop.DBus.Method.NoReply` for a method registered
 * with `hasNoReply = true`.
 *
 * Unlike the two above this is not a backend capability but a defect on whichever backend reports
 * `false` -- both did until #197. Measured by [VtableFlagIntrospectionTest].
 *
 * Provenance: native fixed by #197; the JVM `false` is PENDING on #193 (open). Only the advertised
 * introspection is missing there -- the JVM backend does honour no-reply behaviourally.
 */
internal expect val backendServesMethodNoReply: Boolean

/**
 * Whether the active backend applies a property's
 * [com.monkopedia.sdbus.Flags.PropertyUpdateBehaviorFlags] when it builds the `PropertiesChanged`
 * payload -- skipping properties that announce no change, putting `invalidates` properties in the
 * name-only array, and rejecting an explicitly named property that announces neither.
 *
 * **This flag records an OPEN DECISION on #193, not an accepted limitation.** Unlike the
 * `backendServes*` flags above -- introspection metadata, where each backend's answer is simply
 * what it is -- this is the signal payload a client consumes, and the two backends give different
 * answers to the same question. Which one is right has not been decided: matching native would
 * silently stop broadcasts for `const`/`false` properties and make an ordinary assignment through
 * the `Object.notifying` delegate throw, on a released artifact, so PR #231 priced that change and
 * did not merge it. #193 stays open until the owner rules.
 *
 * So do not read `false` as "fine on JVM" or `true` as "settled in native's favour". Whoever
 * closes #193 flips an `actual` or deletes the flag; until then [PropertiesChangedFlagParityTest]
 * pins both sides so neither can move unobserved.
 *
 * Provenance: #193 -- PENDING (open decision; PR #231 priced one answer and was not merged).
 */
internal expect val backendHonoursEmitsChangedSignalOnEmit: Boolean
