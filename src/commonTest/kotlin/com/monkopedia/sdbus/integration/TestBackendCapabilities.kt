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
 * Both backends are `true` as of #193: the JVM wire backend now carries the interface's
 * deprecated bit from [com.monkopedia.sdbus.InterfaceFlagsVTableItem] into its served
 * introspection, as a direct child of `<interface>`, which is where sd-bus writes it. The
 * annotation is advisory metadata with no behavioural half on either backend, so serving it states
 * no contract the backend could fail to keep. The flag is retained as a regression lever.
 *
 * Provenance: #193 -- FIXED; retained deliberately as a regression lever.
 */
internal expect val backendServesInterfaceLevelDeprecated: Boolean

/**
 * Whether a served object advertises `org.freedesktop.DBus.Property.EmitsChangedSignal` for a
 * property registered with a non-default
 * [com.monkopedia.sdbus.Flags.PropertyUpdateBehaviorFlags].
 *
 * Measured by [VtableFlagIntrospectionTest].
 *
 * **The JVM `false` is a recorded, intentional divergence (#193), not a pending gap.** Unlike
 * interface-level `Deprecated`, this annotation has a behavioural half: it is a promise to clients
 * about what `PropertiesChanged` will carry. Native keeps that promise at emission time
 * (`sd_bus_emit_properties_changed_strv` -- see [backendHonoursEmitsChangedSignalOnEmit]), but the
 * JVM emitter, `WireDbusObject.emitPropertiesChangedSignal`, never reads
 * [com.monkopedia.sdbus.PropertyVTableItem.flags]. Serving the annotation there would make a JVM
 * adaptor advertise `EmitsChangedSignal="false"` and then broadcast the value anyway -- stating a
 * contract its own emitter breaks, which is worse than advertising nothing. It may only flip
 * together with [backendHonoursEmitsChangedSignalOnEmit].
 *
 * Provenance: #193 -- intentional divergence, decided (option 3: serve interface-level
 * `Deprecated`, freeze `EmitsChangedSignal` on JVM).
 */
internal expect val backendServesEmitsChangedSignal: Boolean

/**
 * Whether a served object advertises `org.freedesktop.DBus.Method.NoReply` for a method registered
 * with `hasNoReply = true`.
 *
 * Unlike the two above this is not a backend capability but a defect on whichever backend reports
 * `false` -- both did until #197. Measured by [VtableFlagIntrospectionTest].
 *
 * Both backends are `true`: native since #197, JVM since #332, which writes the annotation inside
 * `<method>` after the args and any `Deprecated`, matching sd-bus. Both backends already honoured
 * no-reply behaviourally, so advertising it states a contract each keeps. The flag is retained as
 * a regression lever.
 *
 * Provenance: native fixed by #197; JVM fixed by #332; retained deliberately as a regression lever.
 */
internal expect val backendServesMethodNoReply: Boolean

/**
 * Whether the active backend applies a property's
 * [com.monkopedia.sdbus.Flags.PropertyUpdateBehaviorFlags] when it builds the `PropertiesChanged`
 * payload -- skipping properties that announce no change, putting `invalidates` properties in the
 * name-only array, and rejecting an explicitly named property that announces neither.
 *
 * **This flag records an INTENTIONAL DIVERGENCE, decided on #193.** Unlike the `backendServes*`
 * flags above -- introspection metadata, where each backend's answer is simply what it is -- this
 * is the signal payload a client consumes, and the two backends give different answers to the same
 * question. Native honours the flags at emission via `sd_bus_emit_properties_changed_strv`; the JVM
 * emitter, `WireDbusObject.emitPropertiesChangedSignal`, never reads
 * [com.monkopedia.sdbus.PropertyVTableItem.flags] and emits every named property with its value.
 *
 * The JVM behaviour is kept deliberately: matching native would silently stop broadcasts for
 * `const`/`false` properties and make an ordinary assignment through the `Object.notifying`
 * delegate throw (`-EDOM` on the explicit-name path), on a released 1.x artifact -- a break
 * `apiCheck` cannot see, because no signature moves. PR #231 priced that change and was not merged.
 * Because the JVM emitter does not honour the flags, the JVM backend also does not advertise them
 * (see [backendServesEmitsChangedSignal]); the two may only change together.
 *
 * [PropertiesChangedFlagParityTest] pins both sides so neither can move unobserved.
 *
 * Provenance: #193 -- intentional divergence, decided (option 3; PR #231 priced the alternative
 * and was not merged).
 */
internal expect val backendHonoursEmitsChangedSignalOnEmit: Boolean
