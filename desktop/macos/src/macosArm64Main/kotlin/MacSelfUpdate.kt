@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.shell.Brand
import io.github.omegadestroyer.pairfree.shell.ReleaseInfo
import io.github.omegadestroyer.pairfree.shell.Updates
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileType
import platform.Foundation.NSFileTypeDirectory
import platform.Foundation.NSItemReplacementDirectory
import platform.Foundation.NSPipe
import platform.Foundation.NSString
import platform.Foundation.NSTask
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.fileHandleWithNullDevice
import platform.Foundation.readDataToEndOfFile
import platform.Foundation.waitUntilExit
import platform.Security.SecKeyCreateWithData
import platform.Security.SecKeyVerifySignature
import platform.Security.kSecAttrKeyClass
import platform.Security.kSecAttrKeyClassPublic
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeECSECPrimeRandom
import platform.Security.kSecKeyAlgorithmECDSASignatureMessageX962SHA256
import platform.posix.memcpy

/**
 * The update check and the swap of the app on macOS. A release of the fork carries `PearPair-<version>-macos-arm64.zip` (the
 * notarized app, zipped with ditto) and its signature (`.sig`, 64 bytes, made with tools/release_signing.py sign and the Mac key).
 * Both come from GitHub over HTTPS; only a zip whose signature checks against the key this app carries is unpacked, and only an
 * app with this app's identifier, the release's version and a valid code signature takes the running app's place.
 */
internal object MacSelfUpdate {
    private const val MAX_BYTES_TEXT = "209715200"
    private const val NOT_WRITABLE = "the app could not be replaced, use the release page"

    /** The bundle identifier a downloaded app must carry (macos/build.gradle.kts writes the same into this app). */
    const val BUNDLE_ID = "io.github.mlaify.pearpair"

    /** True when this copy carries the Mac release key, so it may install an update. */
    val hasKey: Boolean get() = MAC_UPDATE_KEY_X.length == 64 && MAC_UPDATE_KEY_Y.length == 64

    /** The Mac app's file in a release. */
    fun assetName(version: String) = "${Brand.NAME}-$version-macos-arm64.zip"

    fun fetchLatestRelease(): ReleaseInfo? {
        val text = run("/usr/bin/curl", curl(60) + Updates.LATEST_URL) ?: return null
        return Updates.parseLatest(text, true) { assetName(it) }
    }

    /**
     * Downloads [release]'s zip and signature, checks them, puts the new app in the running one's place and returns null: the caller
     * restarts. Otherwise returns a short reason for the screen, with the running app as it was. The settings file is never touched.
     */
    fun install(
        release: ReleaseInfo,
        download: (String, String) -> Boolean = ::downloadFile,
        bundlePath: String = NSBundle.mainBundle.bundlePath,
        keyX: String = MAC_UPDATE_KEY_X,
        keyY: String = MAC_UPDATE_KEY_Y,
    ): String? {
        if (keyX.length != 64 || keyY.length != 64) return "no key"
        val programUrl = release.programUrl ?: return "no Mac app in the release"
        val signatureUrl = release.signatureUrl ?: return "no signature"
        if (!programUrl.startsWith("https://") || !signatureUrl.startsWith("https://")) return "the release files are not https"
        val files = NSFileManager.defaultManager
        notReplaceable(bundlePath, files.isWritableFileAtPath(bundlePath.substringBeforeLast('/')))?.let { return it }

        val folder = temporaryFolder(bundlePath) ?: return "could not create a temporary folder"
        try {
            val zip = "$folder/update.zip"
            val signatureFile = "$zip.sig"
            if (!download(programUrl, zip)) return "download failed"
            if (!download(signatureUrl, signatureFile)) return "signature download failed"
            val signature = readBytes(signatureFile) ?: return "signature download failed"
            if (signature.size != 64) return "the signature is ${signature.size} bytes, not 64"
            val data = readBytes(zip) ?: return "download failed"
            if (!verify(data, signature, keyX, keyY)) return "signature does not match"
            val fresh = unpack(zip, folder, release.version) ?: return "could not unpack the update"
            return replaceBundle(bundlePath, fresh, "$folder/old.app")
        } finally {
            files.removeItemAtPath(folder, null)
        }
    }

    /** Why the app at [bundlePath] cannot be swapped where it is, or null when it can. */
    internal fun notReplaceable(bundlePath: String, folderWritable: Boolean): String? = when {
        !bundlePath.endsWith(".app") -> "this copy is not an app, use the release page"
        // macOS runs an app straight from a download out of a read-only copy elsewhere, so there is nothing here to replace.
        "/AppTranslocation/" in bundlePath -> "move ${Brand.NAME} to the Applications folder and start it from there first"
        !folderWritable -> "the folder ${Brand.NAME} is in is not writable, use the release page"
        else -> null
    }

    /** Moves the running app to [holding] and [fresh] into its place; puts the old one back when the second move fails. */
    internal fun replaceBundle(bundlePath: String, fresh: String, holding: String): String? {
        val files = NSFileManager.defaultManager
        if (!files.moveItemAtPath(bundlePath, holding, null)) return NOT_WRITABLE
        if (!files.moveItemAtPath(fresh, bundlePath, null)) {
            files.moveItemAtPath(holding, bundlePath, null)
            return NOT_WRITABLE
        }
        return null
    }

    /** True when [signature] (64 bytes, r then s) is the key's ECDSA P-256 signature of [message]'s SHA-256, by macOS' own Security framework. */
    internal fun verify(message: ByteArray, signature: ByteArray, keyX: String, keyY: String): Boolean {
        if (message.isEmpty() || signature.size != 64 || keyX.length != 64 || keyY.length != 64) return false
        val point = hex("04$keyX$keyY") ?: return false
        val attributes = CFDictionaryCreateMutable(null, 2, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr) ?: return false
        CFDictionaryAddValue(attributes, kSecAttrKeyType, kSecAttrKeyTypeECSECPrimeRandom)
        CFDictionaryAddValue(attributes, kSecAttrKeyClass, kSecAttrKeyClassPublic)
        val keyData = cfData(point)
        val messageData = cfData(message)
        val signatureData = cfData(derSignature(signature))
        val key = if (keyData != null) SecKeyCreateWithData(keyData, attributes, null) else null
        try {
            if (key == null || messageData == null || signatureData == null) return false
            return SecKeyVerifySignature(key, kSecKeyAlgorithmECDSASignatureMessageX962SHA256, messageData, signatureData, null)
        } finally {
            key?.let { CFRelease(it) }
            keyData?.let { CFRelease(it) }
            messageData?.let { CFRelease(it) }
            signatureData?.let { CFRelease(it) }
            CFRelease(attributes)
        }
    }

    /** A signature of 64 bytes, r then s, as the DER sequence of two integers the Security framework takes. */
    internal fun derSignature(raw: ByteArray): ByteArray {
        fun integer(part: ByteArray): ByteArray {
            val trimmed = part.dropWhile { it == 0.toByte() }.ifEmpty { listOf(0.toByte()) }
            // A set top bit would read as a negative number, so such a value gets a zero byte in front.
            val value = if (trimmed.first() < 0) listOf(0.toByte()) + trimmed else trimmed
            return (listOf(0x02.toByte(), value.size.toByte()) + value).toByteArray()
        }
        val body = integer(raw.copyOfRange(0, 32)) + integer(raw.copyOfRange(32, 64))
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    internal fun hex(text: String): ByteArray? {
        if (text.length % 2 != 0) return null
        return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toIntOrNull(16)?.toByte() ?: return null }
    }

    /**
     * Unpacks [zip] and returns the app in it, or null unless it is `PearPair.app` itself (a folder, not a link) with this app's
     * identifier, the version the release names and a code signature that holds.
     */
    private fun unpack(zip: String, folder: String, version: String): String? {
        val target = "$folder/unpacked"
        run("/usr/bin/ditto", listOf("-x", "-k", zip, target)) ?: return null
        val app = "$target/${Brand.NAME}.app"
        val attributes = NSFileManager.defaultManager.attributesOfItemAtPath(app, null) ?: return null
        if (attributes[NSFileType] != NSFileTypeDirectory) return null
        val bundle = NSBundle.bundleWithPath(app) ?: return null
        if (bundle.bundleIdentifier != BUNDLE_ID) return null
        if (bundle.objectForInfoDictionaryKey("CFBundleVersion") != version) return null
        run("/usr/bin/codesign", listOf("--verify", "--deep", "--strict", app)) ?: return null
        return app
    }

    /** A new folder on the volume the app is on, so that the moves are renames; the system's temporary folder when macOS offers none. */
    private fun temporaryFolder(bundlePath: String): String? {
        val files = NSFileManager.defaultManager
        files.URLForDirectory(NSItemReplacementDirectory, NSUserDomainMask, NSURL.fileURLWithPath(bundlePath), true, null)?.path?.let { return it }
        val path = NSTemporaryDirectory().trimEnd('/') + "/pearpair-update-" + NSUUID().UUIDString
        return path.takeIf { files.createDirectoryAtPath(it, false, null, null) }
    }

    private fun curl(seconds: Int) = listOf(
        "-fsSL", "--proto", "=https", "--tlsv1.2", "--connect-timeout", "20", "--max-time", seconds.toString(), "--max-filesize", MAX_BYTES_TEXT,
    )

    private fun downloadFile(url: String, target: String): Boolean =
        url.startsWith("https://") && run("/usr/bin/curl", curl(300) + listOf("-o", target, url)) != null

    /** Starts the app at [bundlePath] a moment from now, when this one has ended. */
    fun startLater(bundlePath: String = NSBundle.mainBundle.bundlePath): Boolean =
        launch("/bin/sh", listOf("-c", "sleep 1; exec /usr/bin/open \"\$0\"", bundlePath)) != null

    /** Runs the program at [path] to its end and returns what it wrote, or null when it could not start or reported a failure. */
    private fun run(path: String, arguments: List<String>): String? {
        val pipe = NSPipe()
        val task = launch(path, arguments, pipe) ?: return null
        val output = pipe.fileHandleForReading.readDataToEndOfFile()
        task.waitUntilExit()
        if (task.terminationStatus != 0) return null
        return NSString.create(output, NSUTF8StringEncoding)?.toString() ?: ""
    }

    private fun launch(path: String, arguments: List<String>, output: NSPipe? = null): NSTask? {
        val task = NSTask()
        task.executableURL = NSURL.fileURLWithPath(path)
        task.arguments = arguments
        task.standardOutput = output ?: NSFileHandle.fileHandleWithNullDevice
        task.standardError = NSFileHandle.fileHandleWithNullDevice
        return task.takeIf { it.launchAndReturnError(null) }
    }

    private fun readBytes(path: String): ByteArray? {
        val data = NSData.dataWithContentsOfFile(path) ?: return null
        val size = data.length.toInt()
        return ByteArray(size).also { bytes -> if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) } }
    }

    private fun cfData(bytes: ByteArray): CFDataRef? = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.convert()) }
}
