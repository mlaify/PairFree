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
        commonTest {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

// PairFree.app: the app executable in a bundle, so macOS asks for the Bluetooth permission for PairFree itself, not for the program
// that started it. `gradlew -p ../desktop :macos:macApp` builds build/PairFree.app from the debug executable and signs it ad hoc
// (no Developer ID, no notarization): the signature gives macOS a stable identity to remember the permission by.
val appVersion: String = Regex("""APP_VERSION = "([^"]+)"""")
    .find(rootProject.file("shell/src/commonMain/kotlin/AppVersion.kt").readText())
    ?.groupValues?.get(1) ?: error("APP_VERSION not found in shell/src/commonMain/kotlin/AppVersion.kt")
// The Mac app's own count on top of that version (MacVersion.kt): the bundle's version is the two together, as a release's tag is.
val macRevision: String = Regex("""MAC_REVISION = (\d+)""")
    .find(file("src/macosArm64Main/kotlin/MacVersion.kt").readText())
    ?.groupValues?.get(1) ?: error("MAC_REVISION not found in src/macosArm64Main/kotlin/MacVersion.kt")
val appBundle = layout.buildDirectory.dir("PearPair.app")
val bundleParts = layout.buildDirectory.dir("bundle")

val macAppInfoPlist = tasks.register("macAppInfoPlist") {
    val version = appVersion
    val build = "$appVersion.$macRevision"
    val target = bundleParts.map { it.file("Info.plist") }
    inputs.property("version", version)
    inputs.property("build", build)
    outputs.file(target)
    doLast {
        target.get().asFile.apply { parentFile.mkdirs() }.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>CFBundleIdentifier</key>
                <string>io.github.mlaify.pearpair</string>
                <key>CFBundleName</key>
                <string>PearPair</string>
                <key>CFBundleDisplayName</key>
                <string>PearPair</string>
                <key>CFBundleExecutable</key>
                <string>PearPair</string>
                <key>CFBundlePackageType</key>
                <string>APPL</string>
                <key>CFBundleShortVersionString</key>
                <string>$version</string>
                <key>CFBundleVersion</key>
                <string>$build</string>
                <key>CFBundleIconFile</key>
                <string>PairFree</string>
                <key>LSMinimumSystemVersion</key>
                <string>12.0</string>
                <key>NSHighResolutionCapable</key>
                <true/>
                <key>NSBluetoothAlwaysUsageDescription</key>
                <string>PearPair reads and changes the settings of your earbuds over Bluetooth.</string>
            </dict>
            </plist>
            """.trimIndent() + "\n",
        )
    }
}

// The icon: the app's store icon (the same art as Android's launcher icon), converted by macOS' own sips.
val macAppIcon = tasks.register<Exec>("macAppIcon") {
    val source = rootProject.file("../fastlane/metadata/android/en-US/images/icon.png")
    val target = bundleParts.map { it.file("PairFree.icns") }
    inputs.file(source)
    outputs.file(target)
    doFirst { target.get().asFile.parentFile.mkdirs() }
    commandLine("sips", "-s", "format", "icns", source.absolutePath, "--out", target.get().asFile.absolutePath)
}

val macAppAssemble = tasks.register<Sync>("macAppAssemble") {
    val link = kotlin.macosArm64().binaries.getExecutable("app", "DEBUG").linkTaskProvider
    dependsOn(link, macAppInfoPlist, macAppIcon)
    into(appBundle)
    from(link.map { it.outputFile.get() }) {
        include("PairFree.kexe")
        rename { "PearPair" }
        into("Contents/MacOS")
    }
    from(bundleParts.map { it.file("Info.plist") }) { into("Contents") }
    from(bundleParts.map { it.file("PairFree.icns") }) { into("Contents/Resources") }
}

tasks.register<Exec>("macApp") {
    group = "build"
    description = "Builds build/PearPair.app and signs it ad hoc."
    dependsOn(macAppAssemble)
    val bundle = appBundle.map { it.asFile.absolutePath }
    commandLine("codesign", "--force", "--sign", "-", bundle.get())
}
