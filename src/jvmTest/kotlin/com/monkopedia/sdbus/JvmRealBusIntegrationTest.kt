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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * These tests need a *real* bus, and every job that runs them wraps the build in
 * `dbus-run-session` (exporting `DBUS_SYSTEM_BUS_ADDRESS` alongside the session one), so an
 * unreachable bus here is a broken environment rather than a legitimate absence. The connection
 * factories throw an [SdbusException] ("Failed to open bus", issue #81) and that is left to FAIL
 * the test: the early return they used to be swallowed into was recorded by JUnit as a PASS for a
 * case that connected to nothing (issue #227).
 */
class JvmRealBusIntegrationTest {

    // Regression for the BlueZ-on-JVM failure, exercised over the real wire (same-process
    // calls short-circuit through local dispatch and never serialize, so they can't catch
    // this). An empty collection argument used to be serialized with an inferred signature,
    // but an empty value has no element to infer from — so an empty array became the
    // malformed "a" (and an empty dict "a{}"), which makes the daemon drop the connection
    // with "Underlying transport returned -1". Here we call the bus daemon's BecomeMonitor,
    // whose first argument is an `as` filter list, with an empty list: with the fix it
    // serializes as "as" and succeeds; without it the connection is torn down.
    @Test
    fun methodCall_withEmptyArrayArg_overWire_doesNotDropConnection() = runBlocking {
        val connection = createBusConnection()
        val proxy = createProxy(
            connection,
            ServiceName("org.freedesktop.DBus"),
            ObjectPath("/org/freedesktop/DBus")
        )
        try {
            // Empty `as` filters + flags 0. The call must not throw a transport error;
            // a normal reply (or a benign D-Bus error) means the connection survived.
            proxy.callMethod<Unit>(
                InterfaceName("org.freedesktop.DBus.Monitoring"),
                MethodName("BecomeMonitor")
            ) {
                call(emptyList<String>(), 0u)
            }
        } finally {
            proxy.release()
            connection.release()
        }
    }

    @Test
    fun createSystemBusConnection_usesDistinctConnections() {
        val first = createSystemBusConnection()
        val second = createSystemBusConnection()
        try {
            assertNotEquals(first.uniqueName.value, second.uniqueName.value)
        } finally {
            second.release()
            first.release()
        }
    }

    @Test
    fun createSessionBusConnection_usesDistinctConnections() {
        val first = createSessionBusConnection()
        val second = createSessionBusConnection()
        try {
            assertNotEquals(first.uniqueName.value, second.uniqueName.value)
        } finally {
            second.release()
            first.release()
        }
    }

    @Test
    fun connectionAddObjectManager_routesInterfacesAddedOnManagerPath() = runBlocking {
        val suffix = "s${System.nanoTime()}"
        val service = ServiceName("com.monkopedia.sdbus.jvmreal.$suffix")
        val managerPath = ObjectPath("/com/monkopedia/sdbus/jvmreal$suffix")
        val childPath = ObjectPath("${managerPath.value}/child")
        val childInterface = InterfaceName("com.monkopedia.sdbus.jvmreal.$suffix.Interface")
        val objectManagerInterface = InterfaceName("org.freedesktop.DBus.ObjectManager")
        val interfacesAdded = SignalName("InterfacesAdded")

        val serverConnection = createSessionBusConnection(service)
        val proxyConnection = createSessionBusConnection()

        serverConnection.startEventLoop()
        proxyConnection.startEventLoop()
        val managerRegistration = serverConnection.addObjectManager(managerPath)
        val obj = createObject(serverConnection, childPath)
        val proxy = createProxy(proxyConnection, service, managerPath)
        val seen = CompletableDeferred<Message>()
        val signalRegistration = proxy.registerSignalHandler(
            objectManagerInterface,
            interfacesAdded
        ) { message ->
            if (!seen.isCompleted) {
                seen.complete(message)
            }
        }

        try {
            obj.emitInterfacesAddedSignal(listOf(childInterface))
            val message = withTimeout(2_000) { seen.await() }
            assertEquals(managerPath, message.objectPath)
        } finally {
            signalRegistration.release()
            proxy.release()
            obj.release()
            managerRegistration.release()
            proxyConnection.stopEventLoop()
            serverConnection.stopEventLoop()
            proxyConnection.release()
            serverConnection.release()
        }
    }

    @Test
    fun objectManagerGetManagedObjects_returnsManagedChildWithProperties() = runBlocking {
        val suffix = "g${System.nanoTime()}"
        val service = ServiceName("com.monkopedia.sdbus.jvmreal.$suffix")
        val managerPath = ObjectPath("/com/monkopedia/sdbus/jvmreal$suffix")
        val childPath = ObjectPath("${managerPath.value}/child")
        val childInterface = InterfaceName("com.monkopedia.sdbus.jvmreal.$suffix.Interface")
        val valueProperty = PropertyName("value")
        var value = 17

        val serverConnection = createSessionBusConnection(service)
        val proxyConnection = createSessionBusConnection()

        serverConnection.startEventLoop()
        proxyConnection.startEventLoop()
        val managerRegistration = serverConnection.addObjectManager(managerPath)
        val obj = createObject(serverConnection, childPath)
        val registration = obj.addVTable(childInterface) {
            prop(valueProperty) {
                withGetter { value }
            }
        }
        val proxy = createProxy(proxyConnection, service, managerPath)

        try {
            val objects =
                proxy.callMethod<Map<ObjectPath, Map<InterfaceName, Map<PropertyName, Variant>>>>(
                    ObjectManagerProxy.INTERFACE_NAME,
                    MethodName("GetManagedObjects")
                ) {
                }
            assertEquals(
                value,
                objects[childPath]?.get(childInterface)?.get(valueProperty)?.get<Int>()
            )
        } finally {
            registration.release()
            proxy.release()
            obj.release()
            managerRegistration.release()
            proxyConnection.stopEventLoop()
            serverConnection.stopEventLoop()
            proxyConnection.release()
            serverConnection.release()
        }
    }

    @Test
    fun systemBusObjectManagerGetManagedObjects_returnsManagedChildWithProperties() = runBlocking {
        val suffix = "sys${System.nanoTime()}"
        val managerPath = ObjectPath("/com/monkopedia/sdbus/jvmreal$suffix")
        val childPath = ObjectPath("${managerPath.value}/child")
        val childInterface = InterfaceName("com.monkopedia.sdbus.jvmreal.$suffix.Interface")
        val valueProperty = PropertyName("value")
        var value = 23

        val serverConnection = createSystemBusConnection()
        val proxyConnection = createSystemBusConnection()
        val serverUnique = serverConnection.uniqueName.value

        serverConnection.startEventLoop()
        proxyConnection.startEventLoop()
        val managerRegistration = serverConnection.addObjectManager(managerPath)
        val obj = createObject(serverConnection, childPath)
        val registration = obj.addVTable(childInterface) {
            prop(valueProperty) {
                withGetter { value }
            }
        }
        val proxy = createProxy(proxyConnection, ServiceName(serverUnique), managerPath)

        try {
            val objects =
                proxy.callMethod<Map<ObjectPath, Map<InterfaceName, Map<PropertyName, Variant>>>>(
                    ObjectManagerProxy.INTERFACE_NAME,
                    MethodName("GetManagedObjects")
                ) {
                }
            assertEquals(
                value,
                objects[childPath]?.get(childInterface)?.get(valueProperty)?.get<Int>()
            )
        } finally {
            registration.release()
            proxy.release()
            obj.release()
            managerRegistration.release()
            proxyConnection.stopEventLoop()
            serverConnection.stopEventLoop()
            proxyConnection.release()
            serverConnection.release()
        }
    }

    @Test
    fun signalCallback_resolvesSenderCredentialsFromBus() = runBlocking {
        // Exercised on BOTH backends now (epic #93 phase 3b): the wire backend emits the signal over
        // the wire, so the bus stamps the authoritative sender and the receiver resolves the
        // sender's credentials (filled from the local process for a same-process sender), just as
        // the dbus-java backend did (before it was replaced).
        val suffix = "c${System.nanoTime()}"
        val service = ServiceName("com.monkopedia.sdbus.jvmreal.$suffix")
        val objectPath = ObjectPath("/com/monkopedia/sdbus/jvmreal$suffix/credentials")
        val interfaceName = InterfaceName("com.monkopedia.sdbus.jvmreal.$suffix.Credentials")
        val signalName = SignalName("Changed")
        val expectedPid = ProcessHandle.current().pid().toInt()

        val serverConnection = createSessionBusConnection(service)
        val proxyConnection = createSessionBusConnection()
        val serverUnique = serverConnection.uniqueName.value

        val senderSeen = CompletableDeferred<String>()
        val pidSeen = CompletableDeferred<Int>()
        val obj = createObject(serverConnection, objectPath)
        serverConnection.startEventLoop()
        proxyConnection.startEventLoop()
        val proxy = createProxy(proxyConnection, service, objectPath)
        val signalRegistration = proxy.registerSignalHandler(interfaceName, signalName) { message ->
            if (!senderSeen.isCompleted) {
                senderSeen.complete(message.sender?.value.orEmpty())
                pidSeen.complete(message.credsPid)
            }
        }

        try {
            val signal = obj.createSignal(interfaceName, signalName)
            signal.append(1)
            signal.send()

            assertEquals(serverUnique, withTimeout(2_000) { senderSeen.await() })
            assertEquals(expectedPid, withTimeout(2_000) { pidSeen.await() })
        } finally {
            signalRegistration.release()
            proxy.release()
            obj.release()
            proxyConnection.stopEventLoop()
            serverConnection.stopEventLoop()
            proxyConnection.release()
            serverConnection.release()
        }
    }
}
