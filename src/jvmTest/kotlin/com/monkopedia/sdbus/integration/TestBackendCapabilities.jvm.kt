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

// The JVM wire backend now threads Signal.setDestination onto the outgoing wire message, so the
// daemon unicast-routes the directed signal and the recipient sees the destination header (#137).
internal actual val backendDeliversDirectedSignalsUnicast: Boolean = true

// FIXED, #193. WireServeRegistry captures the deprecated bit off InterfaceFlagsVTableItem and
// WireServe writes it as a direct child of <interface>, where sd-bus writes it.
internal actual val backendServesInterfaceLevelDeprecated: Boolean = true

// INTENTIONAL DIVERGENCE, #193 (decided). Not served because the JVM emitter does not honour it
// (backendHonoursEmitsChangedSignalOnEmit is false): advertising it would state a contract the
// emitter breaks. Flip only together with that flag.
internal actual val backendServesEmitsChangedSignal: Boolean = false

// FIXED, #332. WireServeRegistry captures hasNoReply per method and WireServe writes
// Method.NoReply inside <method>, after the args and any Deprecated, where sd-bus writes it.
internal actual val backendServesMethodNoReply: Boolean = true

// INTENTIONAL DIVERGENCE, #193 (decided; see the expect declaration). WireDbusObject reads no
// PropertyUpdateBehaviorFlags, so every property is emitted with its current value whichever flags
// it carries, and nothing is ever rejected. Kept to avoid a silent + loud break on a 1.x artifact.
internal actual val backendHonoursEmitsChangedSignalOnEmit: Boolean = false
