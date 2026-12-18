package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.shell.ReleaseInfo
import platform.Foundation.NSFileManager
import platform.Foundation.NSISOLatin1StringEncoding
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The signature check uses a signature made with OpenSSL (openssl dgst -sha256 -sign, ECDSA P-256) by a throwaway key, the same one
 * the Windows app's test uses: macOS' Security framework must accept it, and refuse a changed message, signature or key.
 */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
class MacSelfUpdateTest {
    private val x = "b9f4e8b2136a80fcf6247745a7d656016fee98a0cb29e9e52b0eb09cfc22e217"
    private val y = "799567da45bf1d9d7a4548a5645be3a95a9e6fef477bb6e604aef54abdacdb33"
    private val signature = MacSelfUpdate.hex(
        "a5f149a4fa8a7a05e58e07103c5b555d58c9c75327c81623b0afe4f19d3a298facbbd40d4734724797ece2e0dc253ac0c5b4102bcc9cfbbff07a8567332674c8",
    )!!
    private val message = "PairFree update test message"
    private val files = NSFileManager.defaultManager

    @Test
    fun aGoodSignatureIsAccepted() {
        assertTrue(MacSelfUpdate.verify(message.encodeToByteArray(), signature, x, y))
    }

    @Test
    fun aChangedMessageSignatureOrKeyIsRefused() {
        assertFalse(MacSelfUpdate.verify("PairFree update test messagE".encodeToByteArray(), signature, x, y))
        val bad = signature.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        assertFalse(MacSelfUpdate.verify(message.encodeToByteArray(), bad, x, y))
        assertFalse(MacSelfUpdate.verify(message.encodeToByteArray(), signature.copyOf(63), x, y))
        assertFalse(MacSelfUpdate.verify(message.encodeToByteArray(), signature, y, x))
        assertFalse(MacSelfUpdate.verify(message.encodeToByteArray(), signature, "", ""))
        assertFalse(MacSelfUpdate.verify(message.encodeToByteArray(), signature, "zz".repeat(32), y))
    }

    @Test
    fun theSignatureBecomesTwoDerIntegers() {
        // r has its top bit set (a zero byte goes in front); s is small (its leading zeros go).
        val raw = ByteArray(64).also { it[0] = 0x80.toByte(); it[31] = 1; it[63] = 5 }
        val der = MacSelfUpdate.derSignature(raw)
        assertEquals(0x30, der[0].toInt())
        assertEquals(der.size - 2, der[1].toInt())
        assertContentEquals(byteArrayOf(0x02, 33, 0, 0x80.toByte()), der.copyOfRange(2, 6))
        assertContentEquals(byteArrayOf(0x02, 1, 5), der.copyOfRange(der.size - 3, der.size))
    }

    @Test
    fun theReleaseFileIsNamedForTheVersion() {
        assertEquals("PearPair-0.30.0.1-macos-arm64.zip", MacSelfUpdate.assetName("0.30.0.1"))
        assertTrue(MAC_VERSION.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")))
    }

    @Test
    fun anAppThatCannotBeSwappedSaysWhy() {
        assertNull(MacSelfUpdate.notReplaceable("/Applications/PearPair.app", true))
        assertTrue(MacSelfUpdate.notReplaceable("/Applications/PearPair.app", false)!!.contains("not writable"))
        assertTrue(MacSelfUpdate.notReplaceable("/private/var/folders/x/AppTranslocation/1/d/PearPair.app", true)!!.contains("Applications"))
        assertTrue(MacSelfUpdate.notReplaceable("/tmp/bin", true)!!.contains("not an app"))
    }

    @Test
    fun theNewAppTakesTheOldOnesPlace() {
        val folder = folder()
        try {
            val app = app(folder, "PearPair.app", "old")
            val fresh = app(folder, "fresh.app", "new")
            assertNull(MacSelfUpdate.replaceBundle(app, fresh, "$folder/held.app"))
            assertEquals("new", read("$app/mark"))
            assertEquals("old", read("$folder/held.app/mark"))
            assertFalse(files.fileExistsAtPath(fresh))
        } finally {
            files.removeItemAtPath(folder, null)
        }
    }

    @Test
    fun aMissingNewAppLeavesTheOldOneInPlace() {
        val folder = folder()
        try {
            val app = app(folder, "PearPair.app", "old")
            assertTrue(MacSelfUpdate.replaceBundle(app, "$folder/none.app", "$folder/held.app") != null)
            assertEquals("old", read("$app/mark"))
        } finally {
            files.removeItemAtPath(folder, null)
        }
    }

    @Test
    fun onlyASignedDownloadIsUnpackedAndTheRunningAppStaysOnAnyFailure() {
        val folder = folder()
        try {
            val app = app(folder, "PearPair.app", "old")
            val release = ReleaseInfo("0.30.0.2", "https://example/page", "https://example/zip", "https://example/sig")
            fun install(body: String, sig: ByteArray, keyX: String = x) = MacSelfUpdate.install(
                release,
                download = { url, target -> if (url.endsWith("zip")) write(target, body.encodeToByteArray()) else write(target, sig) },
                bundlePath = app,
                keyX = keyX,
                keyY = y,
            )
            assertEquals("no key", install(message, signature, keyX = ""))
            assertEquals("signature does not match", install(message + "!", signature))
            assertEquals("the signature is 63 bytes, not 64", install(message, signature.copyOf(63)))
            // The signature holds, but the download is no zip of the app: nothing is swapped.
            assertEquals("could not unpack the update", install(message, signature))
            assertEquals("the release files are not https", MacSelfUpdate.install(release.copy(programUrl = "http://example/zip"), bundlePath = app, keyX = x, keyY = y))
            assertEquals("no Mac app in the release", MacSelfUpdate.install(release.copy(programUrl = null), bundlePath = app, keyX = x, keyY = y))
            assertEquals("old", read("$app/mark"))
        } finally {
            files.removeItemAtPath(folder, null)
        }
    }

    private fun folder(): String {
        val path = NSTemporaryDirectory().trimEnd('/') + "/pearpair-test-" + NSUUID().UUIDString
        assertTrue(files.createDirectoryAtPath(path, true, null, null))
        return path
    }

    private fun app(folder: String, name: String, mark: String): String {
        val path = "$folder/$name"
        assertTrue(files.createDirectoryAtPath(path, true, null, null))
        assertTrue(write("$path/mark", mark.encodeToByteArray()))
        return path
    }

    /** Writes [bytes] as they are: each byte is one Latin-1 character. */
    private fun write(path: String, bytes: ByteArray): Boolean {
        val text = bytes.joinToString("") { (it.toInt() and 0xFF).toChar().toString() }
        @Suppress("CAST_NEVER_SUCCEEDS")
        return (text as NSString).writeToFile(path, true, NSISOLatin1StringEncoding, null)
    }

    private fun read(path: String): String? = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)?.toString()
}
