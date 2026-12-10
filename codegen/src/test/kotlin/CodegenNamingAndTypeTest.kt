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

import com.monkopedia.sdbus.NamingManager.GeneratedType
import com.monkopedia.sdbus.NamingManager.NamingType
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CodegenNamingAndTypeTest {
    @Test
    fun buildTypeMapsPrimitivesCollectionsVariantsAndUnixFd() {
        val types = mutableMapOf<String, NamingType>()

        assertEquals("kotlin.Int", types.buildType("org.example", "i", "i").reference.toString())
        assertEquals("kotlin.UInt", types.buildType("org.example", "u", "u").reference.toString())
        assertEquals(
            "com.monkopedia.sdbus.UnixFd",
            types.buildType("org.example", "fd", "h").reference.toString()
        )
        assertEquals(
            "com.monkopedia.sdbus.Variant",
            types.buildType("org.example", "variant", "v").reference.toString()
        )
        assertEquals(
            "kotlin.collections.List<kotlin.Int>",
            types.buildType("org.example", "list", "ai").reference.toString()
        )
        assertEquals(
            "kotlin.collections.Map<kotlin.String, com.monkopedia.sdbus.Variant>",
            types.buildType("org.example", "dict", "a{sv}").reference.toString()
        )
        assertEquals(
            "kotlin.collections.Map<kotlin.String, kotlin.collections.Map<kotlin.Int, com.monkopedia.sdbus.Variant>>",
            types.buildType("org.example", "nested", "a{sa{iv}}").reference.toString()
        )
    }

    @Test
    fun buildTypeReusesStructSignaturesDeterministically() {
        val types = mutableMapOf<String, NamingType>()

        val first = types.buildType("org.example", "tupleResult", "(is)")
        val second = types.buildType("org.example", "tupleResultAgain", "(is)")

        assertTrue(first is GeneratedType)
        assertSame(first, second)
        first as GeneratedType
        assertEquals("(is)", first.type)
        assertTrue(first.nameReferences.contains("tupleResult"))
        assertTrue(first.nameReferences.contains("tupleResultAgain"))
    }

    @Test
    fun interfaceGenerationAppliesNameManglingAndIsDeterministic() {
        val xml = """
            <node>
              <interface name="Org.Example.CasingTest">
                <method name="set_value">
                  <arg name="result" type="b" direction="out"/>
                  <arg name="class" type="s" direction="in"/>
                </method>
                <method name="duplicate_values">
                  <arg name="value" type="s" direction="out"/>
                  <arg name="value" type="u" direction="out"/>
                </method>
                <property name="snake_case" type="s" access="readwrite"/>
              </interface>
            </node>
        """

        val root = TestXmlSupport.parse(xml)
        val firstRun = InterfaceGenerator()
            .transformXmlToFile(root)
            .associate { it.name to it.toString() }
        val secondRun = InterfaceGenerator()
            .transformXmlToFile(root)
            .associate { it.name to it.toString() }
        assertEquals(firstRun, secondRun)

        val interfaceFile = firstRun["CasingTest"]
        assertNotNull(interfaceFile)
        assertTrue(interfaceFile.contains("package org.example"))
        assertTrue(interfaceFile.contains("suspend fun setValue(`class`: String): Boolean"))
        assertTrue(interfaceFile.contains("var snakeCase: String"))

        val generatedTupleType = firstRun.entries
            .firstOrNull { (name, _) -> name != "CasingTest" }
            ?.value
        assertNotNull(generatedTupleType)
        assertTrue(generatedTupleType.contains("data class"))
        assertTrue(generatedTupleType.contains("val `value`: String"), generatedTupleType)
        assertTrue(generatedTupleType.contains("val value1: UInt"), generatedTupleType)
    }

    @Test
    fun proxyGenerationEscapesKotlinKeywordsInCallBody() {
        val xml = """
            <node>
              <interface name="Org.Example.KeywordTest">
                <method name="DoSomething">
                  <arg name="interface" type="s" direction="in"/>
                  <arg name="result" type="b" direction="out"/>
                </method>
              </interface>
            </node>
        """

        val root = TestXmlSupport.parse(xml)
        val proxyFile = ProxyGenerator()
            .transformXmlToFile(root)
            .first { it.name == "KeywordTestProxy" }
            .toString()

        assertTrue(
            proxyFile.contains("call(`interface`)"),
            "Proxy call() should backtick-escape 'interface': $proxyFile"
        )
    }

    @Test
    fun adaptorGenerationEscapesKotlinKeywordsInSignalCallBody() {
        val xml = """
            <node>
              <interface name="Org.Example.KeywordTest">
                <signal name="StatusChanged">
                  <arg name="interface" type="s"/>
                  <arg name="object" type="s"/>
                </signal>
              </interface>
            </node>
        """

        val root = TestXmlSupport.parse(xml)
        val adaptorFile = AdaptorGenerator()
            .transformXmlToFile(root)
            .first { it.name == "KeywordTestAdaptor" }
            .toString()

        assertTrue(
            adaptorFile.contains("call(`interface`, `object`)"),
            "Adaptor signal call() should backtick-escape keywords: $adaptorFile"
        )
    }

    @Test
    fun namingAnnotationsAreInertUnlessHonored() {
        val root = TestXmlSupport.parse(HINTED_XML)

        val default = InterfaceGenerator().transformXmlToFile(root)
            .associate { it.name to it.toString() }

        assertEquals(setOf("Hinted", "Corner"), default.keys)
        assertTrue(default.getValue("Hinted").contains("val corner: Corner"), default.toString())
        assertTrue(
            default.getValue("Hinted").contains("val extra: Map<String, Variant>"),
            default.toString()
        )
    }

    @Test
    fun honoredNamingAnnotationsRenameStructsAndAliasEverythingElse() {
        val root = TestXmlSupport.parse(HINTED_XML)

        val hinted = InterfaceGenerator(honorNamingAnnotations = true)
            .transformXmlToFile(root)
            .associate { it.name to it.toString() }

        assertEquals(setOf("Hinted", "QPoint", "QVariantMap"), hinted.keys)
        // The struct had a generated class already, so the hint renamed it in place.
        assertTrue(hinted.getValue("QPoint").contains("data class QPoint"), hinted.toString())
        // a{sv} generates nothing, so the hint is a typealias and stays a Map at the call site.
        assertTrue(
            hinted.getValue("QVariantMap")
                .contains("typealias QVariantMap = Map<String, Variant>"),
            hinted.toString()
        )
        assertTrue(hinted.getValue("Hinted").contains("val corner: QPoint"), hinted.toString())
        assertTrue(hinted.getValue("Hinted").contains("val extra: QVariantMap"), hinted.toString())
    }

    @Test
    fun namingAnnotationThatIsNotAKotlinNameFailsLoudly() {
        val root = TestXmlSupport.parse(
            """
            <node>
              <interface name="org.example.Hinted">
                <property name="Corner" type="(ii)" access="read">
                  <annotation name="org.qtproject.QtDBus.QtTypeName"
                              value="QMap&lt;QString,QVariant&gt;"/>
                </property>
              </interface>
            </node>
            """
        )

        val message = assertFailsWith<IllegalArgumentException> {
            InterfaceGenerator(honorNamingAnnotations = true).transformXmlToFile(root)
        }.message

        assertTrue(message.orEmpty().contains("QMap<QString,QVariant>"), message)
    }

    private companion object {
        private val HINTED_XML = """
            <node>
              <interface name="org.example.Hinted">
                <property name="Corner" type="(ii)" access="read">
                  <annotation name="org.qtproject.QtDBus.QtTypeName" value="QPoint"/>
                </property>
                <property name="Extra" type="a{sv}" access="read">
                  <annotation name="org.qtproject.QtDBus.QtTypeName" value="QVariantMap"/>
                </property>
              </interface>
            </node>
        """
    }

    private fun sharedStructPackage(xml: String): String {
        val files = InterfaceGenerator().transformXmlToFile(TestXmlSupport.parse(xml))
        return files.single { it.name != "A" && it.name != "B" }.packageName
    }

    @Test
    fun sharedStructGoesToThePackageThatReferencesItMost() {
        // Two packages, one referencing the struct twice: this used to throw
        // "List has more than one element" (#272).
        val pkg = sharedStructPackage(
            """
            <node>
              <interface name="org.alpha.A">
                <property name="First"  type="(ii)" access="read"/>
                <property name="Second" type="(ii)" access="read"/>
              </interface>
              <interface name="org.beta.B">
                <property name="Third" type="(ii)" access="read"/>
              </interface>
            </node>
            """
        )
        assertEquals("org.alpha", pkg)
    }

    @Test
    fun sharedStructTieBetweenPackagesKeepsTheExistingPick() {
        val pkg = sharedStructPackage(
            """
            <node>
              <interface name="org.alpha.A">
                <property name="First" type="(ii)" access="read"/>
              </interface>
              <interface name="org.beta.B">
                <property name="Third" type="(ii)" access="read"/>
              </interface>
            </node>
            """
        )
        assertEquals("org.beta", pkg)
    }

    @Test
    fun generatedIdentifiersDoNotDependOnTheDefaultLocale() {
        val root = TestXmlSupport.parse(
            """
            <node>
              <interface name="org.example.LocaleTest">
                <property name="Id" type="s" access="read"/>
                <property name="Interface" type="s" access="read"/>
                <signal name="idChanged">
                  <arg name="value" type="s"/>
                </signal>
              </interface>
            </node>
            """
        )

        fun generate(locale: Locale): Map<String, String> {
            val previous = Locale.getDefault()
            Locale.setDefault(locale)
            try {
                return listOf(InterfaceGenerator(), ProxyGenerator(), AdaptorGenerator())
                    .flatMap { it.transformXmlToFile(root) }
                    .associate { it.name to it.toString() }
            } finally {
                Locale.setDefault(previous)
            }
        }

        val reference = generate(Locale.ROOT)
        assertTrue(reference.getValue("LocaleTest").contains("val `interface`: String"))
        assertEquals(reference, generate(Locale.forLanguageTag("tr-TR")))
    }
}
