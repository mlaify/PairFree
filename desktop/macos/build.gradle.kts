// PairFree for macOS, phase 0: the transport and a spike. One command-line program that opens the earbuds' classic serial channel
// through IOBluetooth and reads their state with the shared protocol code. It only reads: no setting is written. The AppKit shell
// (docs/DESKTOP.md) comes later and will live in this module too.

plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    macosArm64 {
        binaries {
            executable {
                entryPoint = "io.github.omegadestroyer.pairfree.macos.main"
                baseName = "PairFreeMacSpike"
                // macOS asks for the Bluetooth permission with the text in an Info.plist; a bare program carries it in this section.
                linkerOpts("-sectcreate", "__TEXT", "__info_plist", "$projectDir/Info.plist")
            }
        }
    }

    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":core"))
            }
        }
    }
}
