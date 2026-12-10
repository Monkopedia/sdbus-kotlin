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

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class CompilationIntegrationTest {

    @Test
    fun generatedCodeWithKotlinKeywordParametersCompiles() {
        val xml = """
            <node>
              <interface name="Org.Example.KeywordTest">
                <method name="DoSomething">
                  <arg name="interface" type="s" direction="in"/>
                  <arg name="object" type="s" direction="in"/>
                  <arg name="result" type="b" direction="out"/>
                </method>
                <signal name="StatusChanged">
                  <arg name="interface" type="s"/>
                  <arg name="object" type="s"/>
                </signal>
              </interface>
            </node>
        """

        val root = TestXmlSupport.parse(xml)
        assertGeneratedCodeCompiles(root, honorNamingAnnotations = false)
    }

    /*
     * Spec-valid names at the edges of the D-Bus name grammar the parser now enforces (#249):
     * leading underscores, digits after the first character, a one-character member, a keyword,
     * and interface elements that are a lone underscore. The maximum-length names are covered by
     * CodegenNameValidationTest instead — a 255-character member names a class file the compiler
     * cannot write on a 255-byte file system, which is a limit of the file system, not of the XML.
     */
    @Test
    fun generatedCodeWithSpecValidEdgeNamesCompiles() {
        val xml = """
            <node>
              <interface name="org._7_zip.Plugin2">
                <method name="_x"><arg name="a" type="s" direction="in"/></method>
                <method name="a1_2"><arg type="i" direction="out"/></method>
                <method name="A"/>
                <method name="fun"/>
                <signal name="_y"><arg name="b" type="u"/></signal>
              </interface>
              <interface name="_._">
                <method name="x9"/>
              </interface>
            </node>
        """

        assertGeneratedCodeCompiles(TestXmlSupport.parse(xml), honorNamingAnnotations = false)
    }

    /*
     * A member name made only of underscores is spec-valid but has nothing to camel-case, and used
     * to crash the generator (#304). Two arguments each, so the struct named after the member and,
     * for a signal, the Flow val and the adaptor's emitter are all derived from it. `_a_` did not
     * crash, but as a signal its Flow and its struct were both named `A` and the proxy did not
     * compile.
     */
    @ParameterizedTest
    @ValueSource(strings = ["_", "__", "___", "_a_"])
    fun generatedCodeWithAnUnderscoreMethodNameCompiles(name: String) = assertGeneratedCodeCompiles(
        TestXmlSupport.parse(
            """
            <node>
              <interface name="org.foo.Probe">
                <method name="$name">
                  <arg name="a" type="s" direction="in"/>
                  <arg name="b" type="i" direction="out"/>
                  <arg name="c" type="s" direction="out"/>
                </method>
              </interface>
            </node>
            """
        ),
        honorNamingAnnotations = false
    )

    @ParameterizedTest
    @ValueSource(strings = ["_", "__", "___", "_a_"])
    fun generatedCodeWithAnUnderscoreSignalNameCompiles(name: String) = assertGeneratedCodeCompiles(
        TestXmlSupport.parse(
            """
            <node>
              <interface name="org.foo.Probe">
                <signal name="$name">
                  <arg name="a" type="s"/>
                  <arg name="b" type="i"/>
                </signal>
              </interface>
            </node>
            """
        ),
        honorNamingAnnotations = false
    )

    /*
     * All of them on one interface, so the names they map to must also be distinct. No member
     * here has a struct of its own, which the two tests above cover.
     */
    @Test
    fun underscoreMemberNamesSideBySideCompile() = assertGeneratedCodeCompiles(
        TestXmlSupport.parse(
            """
            <node>
              <interface name="org.foo.Probe">
                <method name="_"/>
                <method name="__"><arg type="s" direction="out"/></method>
                <method name="___"><arg name="a" type="s" direction="in"/></method>
                <method name="_a_"/>
                <signal name="_"/>
                <signal name="__"><arg name="a" type="s"/></signal>
                <signal name="___"><arg name="a" type="s"/></signal>
                <signal name="_a_"/>
              </interface>
            </node>
            """
        ),
        honorNamingAnnotations = false
    )

    /*
     * The checked-in goldens of every fixture that pins both sides of the naming-annotation flag,
     * compiled as they sit on disk. :compile_test has to leave the `hinted-` side out of its one
     * native compilation (it redeclares the default side), so this is the check that type-checks
     * those files; each side gets its own compilation for the same reason.
     */
    @ParameterizedTest
    @MethodSource("com.monkopedia.sdbus.NamingHintTest#data")
    fun defaultGoldensCompile(testRoot: File) = assertGoldensCompile(testRoot, hinted = false)

    @ParameterizedTest
    @MethodSource("com.monkopedia.sdbus.NamingHintTest#data")
    fun hintedGoldensCompile(testRoot: File) = assertGoldensCompile(testRoot, hinted = true)

    private fun assertGoldensCompile(testRoot: File, hinted: Boolean) {
        val goldens = GoldenFixture.entries.flatMap { it.goldenFiles(testRoot, hinted) }
        // Without this, a fixture whose goldens all went missing would compile nothing and pass.
        assertTrue(goldens.isNotEmpty(), "No goldens to compile in ${testRoot.name}")
        assertCompiles(goldens)
    }

    private fun assertGeneratedCodeCompiles(root: XmlRootNode, honorNamingAnnotations: Boolean) {
        val interfaceFiles = InterfaceGenerator(
            honorNamingAnnotations = honorNamingAnnotations
        ).transformXmlToFile(root)
        val proxyFiles =
            ProxyGenerator(honorNamingAnnotations = honorNamingAnnotations).transformXmlToFile(root)
        val adaptorFiles = AdaptorGenerator(
            honorNamingAnnotations = honorNamingAnnotations
        ).transformXmlToFile(root)

        val srcDir = Files.createTempDirectory("codegen-compile-test-src").toFile()
        try {
            (interfaceFiles + proxyFiles + adaptorFiles).forEach { it.writeTo(srcDir) }
            assertCompiles(srcDir.walkTopDown().filter { it.extension == "kt" }.toList())
        } finally {
            srcDir.deleteRecursively()
        }
    }

    private fun assertCompiles(sourceFiles: List<File>) {
        val outDir = Files.createTempDirectory("codegen-compile-test-out").toFile()
        try {
            val errors = mutableListOf<String>()
            val messageCollector = object : MessageCollector {
                override fun clear() {}
                override fun hasErrors() = errors.isNotEmpty()
                override fun report(
                    severity: CompilerMessageSeverity,
                    message: String,
                    location: CompilerMessageSourceLocation?
                ) {
                    if (severity.isError) errors.add("$location: $message")
                }
            }

            val jvmTarget = System.getProperty("java.specification.version")
            val args = K2JVMCompilerArguments().apply {
                freeArgs = sourceFiles.map { it.absolutePath }
                classpath = System.getProperty("java.class.path")
                destination = outDir.absolutePath
                this.jvmTarget = jvmTarget
                noStdlib = true
            }

            val exitCode = K2JVMCompiler().exec(messageCollector, Services.EMPTY, args)
            assertEquals(
                ExitCode.OK,
                exitCode,
                "Generated code should compile. Errors:\n${errors.joinToString("\n")}"
            )
        } finally {
            outDir.deleteRecursively()
        }
    }
}
