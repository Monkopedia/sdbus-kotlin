package com.monkopedia.sdbus.integration

internal actual object EmptyCollectionWireSupport {
    // PENDING, undecided (see the expect declaration; #26). Message.peekType infers the
    // signature from the decoded value, so a received empty collection reports only the bare
    // container type.
    actual val preservesWireSignatureForEmptyCollections: Boolean = false
}
