// Test-only helpers shared by `:cross_test` and `:stress_test` (#243). Both drive the same native
// peer binary from their `jvmTest` source sets, and neither can see the other's test sources, so
// the helpers live in this small module and each suite's `jvmTest` depends on it. Not published,
// and excluded from apiCheck in the root build: it has no public API contract.
plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

kotlin {
    jvm()

    sourceSets {
        getByName("jvmMain") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
