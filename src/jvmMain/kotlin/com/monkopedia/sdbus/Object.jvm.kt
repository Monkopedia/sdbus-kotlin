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
package com.monkopedia.sdbus

import com.monkopedia.sdbus.internal.jvmdbus.JvmDbusBackendProvider

internal class JvmObject(
    override val connection: Connection,
    override val objectPath: ObjectPath,
    private val backend: com.monkopedia.sdbus.internal.jvmdbus.JvmDbusObject
) : Object {
    override fun emitPropertiesChangedSignal(
        interfaceName: InterfaceName,
        propNames: List<PropertyName>
    ): Unit = backend.emitPropertiesChangedSignal(interfaceName, propNames)

    override fun emitPropertiesChangedSignal(interfaceName: InterfaceName): Unit =
        backend.emitPropertiesChangedSignal(interfaceName)

    override fun emitInterfacesAddedSignal(): Unit = backend.emitInterfacesAddedSignal()

    override fun emitInterfacesAddedSignal(interfaces: List<InterfaceName>): Unit =
        backend.emitInterfacesAddedSignal(interfaces)

    override fun emitInterfacesRemovedSignal(): Unit = backend.emitInterfacesRemovedSignal()

    override fun emitInterfacesRemovedSignal(interfaces: List<InterfaceName>): Unit =
        backend.emitInterfacesRemovedSignal(interfaces)

    override fun addObjectManager(): Resource = backend.addObjectManager()

    override val currentlyProcessedMessage: Message
        get() = backend.currentlyProcessedMessage()

    override fun addVTable(interfaceName: InterfaceName, vtable: List<VTableItem>): Resource =
        backend.addVTable(interfaceName, vtable)

    override fun createSignal(interfaceName: InterfaceName, signalName: SignalName): Signal =
        backend.createSignal(interfaceName, signalName)

    override fun emitSignal(message: Signal): Unit = backend.emitSignal(message)

    override fun release(): Unit = backend.release()
}

actual fun createObject(
    connection: Connection,
    objectPath: ObjectPath,
    runEventLoopThread: Boolean
): Object {
    if (runEventLoopThread) {
        connection.startEventLoop()
    }
    return JvmObject(
        connection,
        objectPath,
        JvmDbusBackendProvider.backend.createObject(connection, objectPath)
    )
}
