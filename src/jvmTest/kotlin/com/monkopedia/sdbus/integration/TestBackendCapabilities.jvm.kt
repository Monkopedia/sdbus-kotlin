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
