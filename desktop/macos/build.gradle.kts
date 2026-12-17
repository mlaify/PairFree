// PairFree for macOS: the transport (IOBluetooth), the AppKit window and the spike. The window is the shared screens of :ui drawn
// with CoreGraphics and AppKit's text (docs/DESKTOP.md); the spike is the command-line check of the transport, kept beside it.

plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    macosArm64 {
        binaries {
            // The spike: build/bin/macosArm64/debugExecutable/PairFreeMacSpike.kexe. It only reads: no setting is written.
            executable {
                entryPoint = "io.github.omegadestroyer.pairfree.macos.main"
                baseName = "PairFreeMacSpike"
                // macOS asks for the Bluetooth permission with the text in an Info.plist; a bare program carries it in this section.
                linkerOpts("-sectcreate", "__TEXT", "__info_plist", "$projectDir/Info.plist")
            }
            // The app: build/bin/macosArm64/appDebugExecutable/PairFree.kexe (task linkAppDebugExecutableMacosArm64).
            executable("app") {
                entryPoint = "io.github.omegadestroyer.pairfree.macos.app.main"
                baseName = "PairFree"
                linkerOpts("-sectcreate", "__TEXT", "__info_plist", "$projectDir/AppInfo.plist")
            }
        }
    }

    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":ui"))
            }
        }
    }
}
