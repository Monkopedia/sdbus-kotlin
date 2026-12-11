@file:OptIn(ExperimentalKotlinGradlePluginApi::class)

import java.util.*
import kotlinx.validation.ExperimentalBCVApi
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink

buildscript {
    dependencies {
        classpath(libs.bundles.dokka)
    }
}
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.bcv)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.hierynomus.license)
    alias(libs.plugins.dokka)
    alias(libs.plugins.vannik.publish)
    signing
}

group = "com.monkopedia"

repositories {
    mavenCentral()
}

val systemdVersion = "257.2-2"

// == BCV setup ==
apiValidation {
    ignoredProjects.addAll(
        listOf("compile_test", "cross_test", "interop_test_support", "stress_test")
    )
    @OptIn(ExperimentalBCVApi::class)
    klib {
        enabled = true
    }
}

kotlin {
    jvm {
        // Pin the JVM bytecode target so the published artifact is deterministic regardless
        // of the JDK used to build it. Consumers (e.g. blue-falcon-sdbus on jvmToolchain(17))
        // can't inline higher-target bytecode; without this, a build on JDK 21 would emit
        // JVM-21 bytecode and break every JVM-17 consumer.
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xexpect-actual-classes")
        }
    }
    linuxX64 {
        binaries {
            sharedLib { }
        }
        compilations.getByName("main") {
            cinterops {
                create("sdbus-$systemdVersion")
            }
        }
        compilerOptions {
            freeCompilerArgs.set(
                listOf(
                    "-opt-in=kotlinx.cinterop.ExperimentalForeignApi",
                    "-Xexpect-actual-classes"
                )
            )
        }
    }
    // Not working quite yet.
    linuxArm64 {
        binaries {
            sharedLib { }
        }
        compilations.getByName("main") {
            cinterops {
                create("sdbus-$systemdVersion")
            }
        }
        compilerOptions {
            freeCompilerArgs.set(
                listOf(
                    "-opt-in=kotlinx.cinterop.ExperimentalForeignApi",
                    "-Xexpect-actual-classes"
                )
            )
        }
    }
    applyDefaultHierarchyTemplate()
    sourceSets {
        getByName("commonMain") {
            dependencies {
                implementation(libs.kotlinx.coroutines)
                // kotlinx-serialization types (KSerializer, the serializer companions) are part
                // of the public API surface (e.g. Variant, UnixFd.Companion), so expose as api.
                api(libs.kotlinx.serialization)
                implementation(libs.kotlinx.atomicfu)
            }
        }
        getByName("jvmMain") {
            dependencies {
                implementation(libs.kotlinx.coroutines)
                implementation(libs.kotlinx.serialization)
                // Owned D-Bus connection (epic #93): the JVM backend talks to the bus over a raw
                // AF_UNIX socket via junixsocket and our own marshaller/dispatch — no dbus-java.
                // junixsocket is a direct dependency so the owned connection can use AFUNIXSocket.
                implementation(libs.junixsocket.core)
                implementation(kotlin("stdlib"))
            }
        }
        getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.mockk)
            }
        }
        getByName("nativeMain") {
            dependencies {
                implementation(libs.kotlinx.coroutines)
                implementation(libs.kotlinx.serialization)
                implementation(kotlin("stdlib"))
            }
        }
        getByName("nativeTest") {
            dependencies {
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

fun firstExistingPath(vararg candidates: String): String? =
    candidates.firstOrNull { rootProject.file(it).exists() }

val overrides = buildMap<String, String> {
    firstExistingPath(
        "/usr/bin/ld.gold",
        "/usr/bin/ld"
    )?.let { put("linker.linux_x64", it) }

    firstExistingPath(
        "/usr/bin/aarch64-linux-gnu-ld.gold",
        "/usr/bin/aarch64-linux-gnu-ld",
        "/usr/bin/aarch64-linux-gnu-ld.bfd"
    )?.let { put("linker.linux_x64-linux_arm64", it) }
}.entries.map { "-Xoverride-konan-properties=${it.key}=${it.value}" }

fun systemdLibDirForTask(taskName: String): String? = when {
    taskName.contains("LinuxX64", ignoreCase = true) ->
        rootProject.file("libs/x86_64/$systemdVersion/lib").absolutePath

    taskName.contains("LinuxArm64", ignoreCase = true) ->
        rootProject.file("libs/aarch64/$systemdVersion/lib").absolutePath

    else -> null
}

fun arm64RuntimeLibDirs(): List<String> = listOf(
    "/lib/aarch64-linux-gnu",
    "/usr/lib/aarch64-linux-gnu",
    "/usr/aarch64-linux-gnu/lib"
).map { rootProject.file(it) }
    .filter { it.exists() }
    .map { it.absolutePath }

// Configured lazily via withType/configureEach rather than an eager `tasks.all`: realizing every
// task at configuration time also realizes the Kotlin plugin's `build` task, whose creation calls
// the deprecated Configuration.getTaskDependencyFromProjectDependency (removed in Gradle 10).
tasks.withType<KotlinNativeLink>().configureEach {
    val localSystemdLibDir = systemdLibDirForTask(name)
    toolOptions {
        freeCompilerArgs.addAll(overrides)
        if (localSystemdLibDir != null) {
            freeCompilerArgs.addAll(
                listOf(
                    "-linker-option",
                    "-L$localSystemdLibDir",
                    "-linker-option",
                    "-Wl,-rpath,$localSystemdLibDir"
                )
            )
        }
        if (name.contains("LinuxArm64", ignoreCase = true)) {
            freeCompilerArgs.addAll(
                listOf(
                    "-linker-option",
                    "-Wl,--allow-shlib-undefined"
                )
            )
            arm64RuntimeLibDirs().forEach { armLibDir ->
                freeCompilerArgs.addAll(
                    listOf(
                        "-linker-option",
                        "-L$armLibDir",
                        "-linker-option",
                        "-Wl,-rpath-link,$armLibDir"
                    )
                )
            }
        }
    }
}

tasks.withType<KotlinNativeCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.addAll(overrides)
    }
}

tasks.register("crossRuntimeInteropTests") {
    group = "verification"
    description = "Runs JVM/native direct-bus interop tests in the dedicated cross_test module."
    dependsOn(":cross_test:jvmInteropTest")
}

// Without a root `test`, the name resolved only into `:codegen:test` and `:plugin:test`, so a bare
// `./gradlew test` went green — with or without a bus — having run none of the library's suites
// (#225). The root task now runs them, and refuses up front when there is no session bus rather
// than letting the bus-less half of `:jvmTest`/`:linuxX64Test` fail one test at a time. Declared
// as an input per #188.
val requireSessionBus = tasks.register("requireSessionBus") {
    description = "Fails unless DBUS_SESSION_BUS_ADDRESS is set; guards `test`."
    val sessionBus = providers.environmentVariable("DBUS_SESSION_BUS_ADDRESS")
    inputs.property("DBUS_SESSION_BUS_ADDRESS", sessionBus).optional(true)
    doLast {
        if (sessionBus.orNull.isNullOrBlank()) {
            throw GradleException(
                """
                |`test` runs the library's D-Bus suites, which need a session bus, and
                |DBUS_SESSION_BUS_ADDRESS is not set. Run it under one:
                |    dbus-run-session -- ./gradlew test
                |With no bus available, `./gradlew :codegen:test :plugin:test` runs only the
                |bus-less codegen and plugin suites.
                """.trimMargin()
            )
        }
    }
}
tasks.withType<org.gradle.api.tasks.testing.AbstractTestTask>().configureEach {
    mustRunAfter(requireSessionBus)
}
tasks.register("test") {
    group = "verification"
    description = "Runs the library's test suites (needs a D-Bus session bus)."
    dependsOn(requireSessionBus, "allTests")
}

// The GC-cleaner soak suites (Cleaner*SoakTest) are probabilistic by nature (they force GC and poll
// for finalizers), so by default they are EXCLUDED from every test run to keep the PR gate flake-free.
// Passing `-PgcSoak` inverts this to run ONLY the soak suites (see the cleaner-soak job in
// stress-matrix.yaml). Driving the selection from this gate — rather than a command-line `--tests`
// filter — is deliberate: `--tests` across multiple test tasks (`:linuxX64Test :jvmTest`) is applied
// to only one task and silently runs the other unfiltered, which ran the full integration suite in CI.
//
// Every test task this gate touches owns soak suites (2 in nativeTest, 1 in jvmTest), so an include
// pattern that matches nothing means the suites were renamed or moved, never a legitimate absence —
// hence `failOnNoMatchingTests` is left at its default of `true`. It used to be forced to `false`,
// which turned exactly that mistake into a green nightly (#196). Note it only covers the JVM half:
// the Kotlin/Native test task does not honour the flag and stays green on an empty selection, so the
// cleaner-soak job additionally asserts against the JUnit XML both halves write.
val gcSoakSuites = "com.monkopedia.sdbus.unit.Cleaner*SoakTest"
tasks.withType<org.gradle.api.tasks.testing.AbstractTestTask>().configureEach {
    if (project.hasProperty("gcSoak")) {
        filter.includeTestsMatching(gcSoakSuites)
    } else {
        filter.excludeTestsMatching(gcSoakSuites)
    }
}

// SDBUS_REQUIRE_FD_SUPPORT turns the UnixFd suites' "junixsocket has no native support" skip into a
// failure (FdTestSupport.jvm.kt, #245). A test task's environment is not an up-to-date input, so
// declare it — otherwise newly setting it replays the previous, skipped result (#188).
tasks.named<Test>("jvmTest") {
    inputs.property(
        "SDBUS_REQUIRE_FD_SUPPORT",
        providers.environmentVariable("SDBUS_REQUIRE_FD_SUPPORT")
    ).optional(true)
}

val dokkaAssets = rootProject.file("dokka/assets").listFiles()?.toList().orEmpty()
val dokkaLogoStyleSheet = rootProject.file("dokka/styles/logo-styles.css")

dokka {
    dokkaPublications.named("html") {
        outputDirectory.set(projectDir.resolve("build/dokka"))
        // #254: Dokka only *prints* `Couldn't resolve link: [...]`, so the docs build used to exit
        // BUILD SUCCESSFUL with dead KDoc links and pages.yaml published them anyway — the only
        // thing between a broken link and github.io was somebody counting warnings by hand.
        // failOnWarning makes the expected count zero rather than a baseline someone edits upward,
        // and asserting it in the build (not in a workflow) means a local run of this task fails
        // exactly the way CI does.
        //
        // Deliberately broader than "unresolved links": it fails on ANY Dokka warning. Measured at
        // 20dcae6 that is a distinction without a difference — every warning this task emitted was
        // an unresolved link (8 of 8) — and the broad gate needs no log parsing, so unlike a grep
        // for `Couldn't resolve link` it cannot be defeated by Dokka rewording that message. If a
        // future Dokka emits some new warning category, fix it or suppress that category; turning
        // this flag back off restores the #254 defect wholesale.
        failOnWarning.set(true)
    }
    dokkaSourceSets.configureEach {
        includes.from(rootProject.file("dokka/moduledoc.md"))
    }
    pluginsConfiguration.html {
        customAssets.from(dokkaAssets)
        customStyleSheets.from(dokkaLogoStyleSheet)
    }
}
mavenPublishing {
    pom {
        name.set(project.name)
        description.set("A kotlin/native dbus client")
        url.set("https://www.github.com/Monkopedia/sdbus-kotlin")
        licenses {
            license {
                name.set("GNU LESSER GENERAL PUBLIC LICENSE Version 3, 29 June 2007")
                url.set("https://www.gnu.org/licenses/lgpl-3.0.txt")
            }
        }
        developers {
            developer {
                id.set("monkopedia")
                name.set("Jason Monk")
                email.set("monkopedia@gmail.com")
            }
        }
        scm {
            connection.set("scm:git:git://github.com/Monkopedia/sdbus-kotlin.git")
            developerConnection.set("scm:git:ssh://github.com/Monkopedia/sdbus-kotlin.git")
            url.set("https://github.com/Monkopedia/sdbus-kotlin/")
        }
    }
    publishToMavenCentral(automaticRelease = true)

    // SNAPSHOT builds (e.g. publishToMavenLocal for downstream testing) are not signed:
    // Maven Central doesn't require signatures for snapshots, and it avoids needing a GPG
    // key for local cross-project validation.
    if (!version.toString().endsWith("SNAPSHOT")) {
        signAllPublications()
    }
}

// Every checked-in .kt file in the tree, minus generated code, which is header-less by design: the
// codegen goldens, compile_test, and the copy of the ExampleInterfaceTest golden in commonTest.
// Build, Gradle and Kotlin cache directories are excluded so the check reads no other task's
// outputs: that overlap is why licenseCheckForKotlin used to depend on every compile, link and test
// task, which made a header check run the whole bus-requiring test suite and kept it out of CI
// (#201). `.claude/` holds agent worktrees, i.e. whole copies of the tree.
fun licenseSources() = fileTree(project.projectDir) {
    include("**/*.kt")
    exclude("**/test/resources/**/*.kt")
    exclude("**/compile_test/**/*.kt")
    exclude("src/commonTest/kotlin/com/example/**")
    exclude("**/build/**", "**/.gradle/**", "**/.kotlin/**", ".claude/**")
}
tasks.register(
    "licenseCheckForKotlin",
    com.hierynomus.gradle.license.tasks.LicenseCheck::class
) {
    source = licenseSources()
    // The check matches the LGPL notice only, not license-header.txt's copyright lines. Those carry
    // the current year, so checking them would fail every file each January; and they differ by
    // design, since files ported from sdbus-c++ keep the upstream copyright holders while new files
    // (the JVM backend, for one) name only their own author. With strictCheck off, a file passes
    // when its header contains this notice.
    header = rootProject.file("license-notice.txt")
}
tasks["license"].dependsOn("licenseCheckForKotlin")
tasks.register(
    "licenseFormatForKotlin",
    com.hierynomus.gradle.license.tasks.LicenseFormat::class
) {
    source = licenseSources()
    // Format writes license-header.txt into files that lack a header. Its "header already present"
    // detection looks for the word "copyright", which our `(C) …` lines never contain, so on its
    // own it prepended a second header to every file (#336). A file whose header contains the
    // LGPL notice (the same test licenseCheckForKotlin applies) is accepted as already licensed.
    validHeaders = ValidHeaderFiles(files("license-notice.txt"))
}

// The plugin (0.16.1) declares validHeaders as a FileCollection but passes it unconverted to a
// constructor that takes a Collection<File>, so a plain FileCollection fails Groovy's constructor
// lookup at execution time. This wrapper is both.
class ValidHeaderFiles(private val files: FileCollection) :
    AbstractCollection<File>(),
    FileCollection by files {
    override val size: Int get() = files.files.size
    override fun iterator(): MutableIterator<File> = files.files.toMutableList().iterator()
    override fun contains(element: File): Boolean = files.contains(element)
    override fun isEmpty(): Boolean = files.isEmpty
}
tasks["licenseFormat"].dependsOn("licenseFormatForKotlin")

license {
    header = rootProject.file("license-header.txt")
    skipExistingHeaders = true
    strictCheck = false
    ext["year"] = Calendar.getInstance().get(Calendar.YEAR)
    ext["name"] = "Jason Monk"
    ext["email"] = "monkopedia@gmail.com"
}

allprojects {
    if (name == "compile_test") return@allprojects
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        // Not an Android project: the android_studio style (with .editorconfig's
        // ktlint_code_style) is kept for its 100-column formatting rules, which the tree follows.
        android.set(true)
        filter {
            exclude("**/test/resources/**/*.kt", "**/compile_test/**/*.kt")
        }
    }
}

if (!version.toString().endsWith("SNAPSHOT")) {
    signing {
        useGpgCmd()
        sign(publishing.publications)
    }
}
