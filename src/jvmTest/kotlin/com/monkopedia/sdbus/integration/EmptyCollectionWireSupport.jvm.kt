package com.monkopedia.sdbus.integration

internal actual object EmptyCollectionWireSupport {
    // PENDING, tracked by #320 (see the expect declaration; added under #26). Message.peekType
    // infers the signature from the decoded value, so a received empty collection reports only
    // the bare container type.
    actual val preservesWireSignatureForEmptyCollections: Boolean = false
}
