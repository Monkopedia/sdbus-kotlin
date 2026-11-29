/**
 *
 * (C) 2016 - 2021 KISTLER INSTRUMENTE AG, Winterthur, Switzerland
 * (C) 2016 - 2024 Stanislav Angelovic <stanislav.angelovic@protonmail.com>
 * (C) 2024 - 2025 Jason Monk <monkopedia@gmail.com>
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
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The D-Bus specification's name grammar, which [parseIntrospectionXml] holds interface, method and
 * signal names to before any code is generated. Each refused name used to either generate Kotlin
 * that does not compile or crash with a `NoSuchElementException` naming nothing; each accepted one
 * is a spec-valid edge the check must not touch.
 */
class CodegenNameValidationTest {

    @Test
    fun methodNameWithABacktick_isRefusedRatherThanBreakingOutOfItsEscaping() = assertRefused(
        method("Ev`il"),
        "Method name \"Ev`il\" in interface org.foo.Probe is not a valid D-Bus member name: it " +
            "contains '`', and a name may only contain the ASCII characters [A-Za-z0-9_]."
    )

    @Test
    fun methodNameWithANewline_isRefusedAndTheNewlineShownEscaped() = assertRefused(
        method("Ev\nil"),
        "Method name \"Ev\\u000Ail\" in interface org.foo.Probe is not a valid D-Bus member " +
            "name: it contains '\\u000A', and a name may only contain the ASCII characters " +
            "[A-Za-z0-9_]."
    )

    @Test
    fun methodNameWithASpace_isRefused() = assertRefused(
        method("Ev il"),
        "Method name \"Ev il\" in interface org.foo.Probe is not a valid D-Bus member name: it " +
            "contains ' ', and a name may only contain the ASCII characters [A-Za-z0-9_]."
    )

    @Test
    fun methodNameWithADollar_isRefused() = assertRefused(
        method("Ev\$il"),
        "Method name \"Ev\$il\" in interface org.foo.Probe is not a valid D-Bus member name: it " +
            "contains '\$', and a name may only contain the ASCII characters [A-Za-z0-9_]."
    )

    @Test
    fun emptyMethodName_isRefusedRatherThanCrashing() = assertRefused(
        method(""),
        "Method name \"\" in interface org.foo.Probe is not a valid D-Bus member name: it is empty."
    )

    @Test
    fun emptyInterfaceName_isRefusedRatherThanCrashing() = assertRefused(
        method("M", intf = ""),
        "Interface name \"\" is not a valid D-Bus interface name: it is empty."
    )

    @Test
    fun signalNames_areHeldToTheSameRules() {
        assertRefused(
            signal("Ev`il"),
            "Signal name \"Ev`il\" in interface org.foo.Probe is not a valid D-Bus member name: " +
                "it contains '`', and a name may only contain the ASCII characters [A-Za-z0-9_]."
        )
        assertRefused(
            signal(""),
            "Signal name \"\" in interface org.foo.Probe is not a valid D-Bus member name: it is " +
                "empty."
        )
    }

    @Test
    fun memberNameBeginningWithADigit_isRefused() = assertRefused(
        method("1abc"),
        "Method name \"1abc\" in interface org.foo.Probe is not a valid D-Bus member name: " +
            "\"1abc\" begins with a digit."
    )

    @Test
    fun memberNameWithAPeriod_isRefused() = assertRefused(
        method("a.b"),
        "Method name \"a.b\" in interface org.foo.Probe is not a valid D-Bus member name: it " +
            "contains '.', and a name may only contain the ASCII characters [A-Za-z0-9_]."
    )

    @Test
    fun memberNameOneOverTheMaximumLength_isRefused() = assertRefused(
        method("M" + "a".repeat(255)),
        "Method name \"M${"a".repeat(255)}\" in interface org.foo.Probe is not a valid D-Bus " +
            "member name: it is 256 characters long, over the maximum name length of 255."
    )

    @Test
    fun interfaceNameWithABacktick_isRefused() = assertRefused(
        method("M", intf = "org.foo.Ev`il"),
        "Interface name \"org.foo.Ev`il\" is not a valid D-Bus interface name: it contains '`', " +
            "and a name may only contain the ASCII characters [A-Za-z0-9_]."
    )

    @Test
    fun interfaceNameWithOneElement_isRefused() = assertRefused(
        method("M", intf = "Probe"),
        "Interface name \"Probe\" is not a valid D-Bus interface name: it has one element, " +
            "and an interface name needs at least two, separated by '.'."
    )

    @Test
    fun interfaceNameWithAnEmptyElement_isRefused() {
        val reason = "is not a valid D-Bus interface name: it has an empty element."
        assertRefused(method("M", intf = "org..Probe"), "Interface name \"org..Probe\" $reason")
        assertRefused(method("M", intf = "org.foo."), "Interface name \"org.foo.\" $reason")
    }

    @Test
    fun interfaceNameElementBeginningWithADigit_isRefused() = assertRefused(
        method("M", intf = "org.7zip.Probe"),
        "Interface name \"org.7zip.Probe\" is not a valid D-Bus interface name: \"7zip\" begins " +
            "with a digit."
    )

    @Test
    fun interfaceNameWithAHyphen_isRefused() = assertRefused(
        method("M", intf = "org.foo-bar.Probe"),
        "Interface name \"org.foo-bar.Probe\" is not a valid D-Bus interface name: it contains " +
            "'-', and a name may only contain the ASCII characters [A-Za-z0-9_]."
    )

    @Test
    fun interfaceNameOneOverTheMaximumLength_isRefused() {
        val name = "org.foo." + "P".repeat(48) + ".Q".repeat(100)
        assertEquals(256, name.length)
        assertRefused(
            method("M", intf = name),
            "Interface name \"$name\" is not a valid D-Bus interface name: it is 256 characters " +
                "long, over the maximum name length of 255."
        )
    }

    @Test
    fun interfaceInANestedNode_isChecked() = assertRefused(
        "<node><node name=\"child\"><interface name=\"org.foo.Probe\"><method name=\"\"/>" +
            "</interface></node></node>",
        "Method name \"\" in interface org.foo.Probe is not a valid D-Bus member name: it is empty."
    )

    @Test
    fun specValidEdgeNames_stillGenerate() {
        val maxInterface = "org.foo." + "P".repeat(47) + ".Q".repeat(100)
        assertEquals(255, maxInterface.length)
        val members = listOf("_x", "a1_2", "A", "fun", "x9", "M" + "a".repeat(254))
        val interfaces = listOf("org._7_zip.Plugin", "org.foo1.Probe2", "_._", "a.b", maxInterface)
        for (name in members) assertGenerates(method(name))
        for (name in members) assertGenerates(signal(name))
        for (name in interfaces) assertGenerates(method("M", intf = name))
    }

    /**
     * The specification exempts property names from the member name rules and places none on
     * argument names, so neither is refused — the control that the check is the specification's
     * grammar and not a stricter one.
     */
    @Test
    fun propertyAndArgumentNamesOutsideTheMemberGrammar_areNotRefused() {
        val root = TestXmlSupport.parse(
            "<node><interface name=\"org.foo.Probe\">" +
                "<property name=\"connection-status\" type=\"s\" access=\"read\"/>" +
                "<method name=\"M\"><arg name=\"some-arg\" type=\"s\" direction=\"in\"/></method>" +
                "</interface></node>"
        )
        val intf = root.interfaces.single()
        assertEquals("connection-status", intf.properties.single().name)
        assertEquals("some-arg", intf.methods.single().args.single().name)
    }

    private fun assertRefused(xml: String, expected: String) {
        val error = assertFailsWith<IllegalArgumentException> { TestXmlSupport.parse(xml) }
        assertEquals(expected, error.message)
    }

    private fun assertGenerates(xml: String) {
        val root = TestXmlSupport.parse(xml)
        val files = listOf(InterfaceGenerator(), ProxyGenerator(), AdaptorGenerator())
            .flatMap { it.transformXmlToFile(root) }
        assertTrue(files.isNotEmpty(), "Nothing generated for $xml")
        files.forEach { it.toString() }
    }

    private fun method(name: String, intf: String = "org.foo.Probe") =
        "<node><interface name=\"${intf.attr}\"><method name=\"${name.attr}\">" +
            "<arg name=\"x\" type=\"s\" direction=\"in\"/></method></interface></node>"

    private fun signal(name: String) =
        "<node><interface name=\"org.foo.Probe\"><signal name=\"${name.attr}\">" +
            "<arg name=\"x\" type=\"s\"/></signal></interface></node>"

    /** XML-escaped for an attribute value; a literal newline there is normalised to a space. */
    private val String.attr: String
        get() = replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
            .replace("\n", "&#10;")
}
