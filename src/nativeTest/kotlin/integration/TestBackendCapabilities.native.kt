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

// #137 (fixed). sd-bus routes directed signals to the destination alone and exposes the
// destination header.
internal actual val backendDeliversDirectedSignalsUnicast: Boolean = true

// #193 (fixed; both backends serve it). sd-bus writes the interface's SD_BUS_VTABLE_DEPRECATED bit
// into the introspection it generates.
internal actual val backendServesInterfaceLevelDeprecated: Boolean = true

// #193 (JVM intentionally diverges). sd-bus writes const / invalidates / false for the property emit
// bits (the D-Bus default, "true", is deliberately left implicit).
internal actual val backendServesEmitsChangedSignal: Boolean = true

// sd-bus writes org.freedesktop.DBus.Method.NoReply for SD_BUS_VTABLE_METHOD_NO_REPLY. Until #197
// that bit never reached it: Flags.toSdBusMethodFlags OR-ed the branch with a literal 0u.
internal actual val backendServesMethodNoReply: Boolean = true

// sd-bus applies the emit bits in emit_properties_changed_on_interface (bus-objects.c): the
// names==NULL path skips anything without EMITS_CHANGE and sends nothing when that empties the
// message, and the explicit-name path assert_returns -EDOM instead of skipping. #193 (JVM
// intentionally diverges -- see the expect declaration).
internal actual val backendHonoursEmitsChangedSignalOnEmit: Boolean = true
