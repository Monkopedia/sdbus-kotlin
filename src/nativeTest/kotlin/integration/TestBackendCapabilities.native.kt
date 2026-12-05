package com.monkopedia.sdbus.integration

// #137 (fixed). sd-bus routes directed signals to the destination alone and exposes the
// destination header.
internal actual val backendDeliversDirectedSignalsUnicast: Boolean = true

// #193 (the JVM side is pending). sd-bus writes the interface's SD_BUS_VTABLE_DEPRECATED bit into
// the introspection it generates.
internal actual val backendServesInterfaceLevelDeprecated: Boolean = true

// #193 (the JVM side is pending). sd-bus writes const / invalidates / false for the property emit
// bits (the D-Bus default, "true", is deliberately left implicit).
internal actual val backendServesEmitsChangedSignal: Boolean = true

// sd-bus writes org.freedesktop.DBus.Method.NoReply for SD_BUS_VTABLE_METHOD_NO_REPLY. Until #197
// that bit never reached it: Flags.toSdBusMethodFlags OR-ed the branch with a literal 0u.
internal actual val backendServesMethodNoReply: Boolean = true

// sd-bus applies the emit bits in emit_properties_changed_on_interface (bus-objects.c): the
// names==NULL path skips anything without EMITS_CHANGE and sends nothing when that empties the
// message, and the explicit-name path assert_returns -EDOM instead of skipping. Refs #193 (OPEN --
// see the expect declaration; this is sd-bus's contract, not a ruling on which backend is right).
internal actual val backendHonoursEmitsChangedSignalOnEmit: Boolean = true
