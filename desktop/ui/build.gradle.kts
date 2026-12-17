// The desktop apps' screens and the small toolkit they are drawn with, in common Kotlin for Windows, Linux and later macOS
// (docs/DESKTOP.md). The toolkit draws through the Canvas interface; each system's module backs it with its own drawing calls.

plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    mingwX64()
    linuxX64()
    // macOS (desktop/macos) is built on a Mac only: Kotlin/Native needs Xcode for it.
    if (System.getProperty("os.name").startsWith("Mac")) macosArm64()

    sourceSets {
        commonMain {
            dependencies {
                api(project(":shell"))
            }
        }
        commonTest {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
