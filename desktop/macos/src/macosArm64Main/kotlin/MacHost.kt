@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.shell.ReleaseInfo
import io.github.omegadestroyer.pairfree.ui.Host
import io.github.omegadestroyer.pairfree.ui.TonePlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.AppKit.NSApplication
import platform.AppKit.NSPasteboard
import platform.AppKit.NSPasteboardTypeString
import platform.AppKit.NSWorkspace
import platform.Foundation.NSURL

/** What only macOS can do for the shared screens. AppKit is called on the main thread only. */
internal class MacHost(override val settingsPath: String) : Host {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun openBluetoothSettings() = openUrl("x-apple.systempreferences:com.apple.BluetoothSettings")

    override fun showWindow() = runOnMain { showMainWindow() }

    override fun exit() = runOnMain { NSApplication.sharedApplication.terminate(null) }

    // STUB: no file dialogs yet (NSOpenPanel/NSSavePanel), so importing and exporting EQ profiles does nothing on macOS.
    override fun openTextFile(): String? = null

    // STUB: see openTextFile.
    override fun saveTextFile(name: String, text: String): Boolean = false

    override fun openUrl(url: String) = runOnMain {
        NSURL.URLWithString(url)?.let { NSWorkspace.sharedWorkspace.openURL(it) }
    }

    override fun copyText(text: String) = runOnMain {
        val board = NSPasteboard.generalPasteboard
        board.clearContents()
        board.setString(text, NSPasteboardTypeString)
    }

    override val tones: TonePlayer = SilentTonePlayer { runOnMain(it) }

    override fun background(work: () -> Unit) {
        scope.launch { work() }
    }

    override fun runOnUi(work: () -> Unit) = runOnMain(work)

    // STUB: there is no macOS release to update to yet, so the update check is neither offered nor run.
    override val canInstallUpdates: Boolean get() = false

    override val canCheckUpdates: Boolean get() = false

    override fun fetchLatestRelease(): ReleaseInfo? = null

    override fun installUpdate(release: ReleaseInfo): String? = "PairFree for macOS cannot update itself yet"
}

/**
 * STUB: macOS plays no tones yet (the hearing tests, the fit tone and the seal check need them; AVAudioEngine later). It says it
 * cannot set the volume, so the tests whose levels matter do not start, and a tone that does not loop ends at once.
 */
private class SilentTonePlayer(private val onUi: (() -> Unit) -> Unit) : TonePlayer {
    override fun play(hz: Float, levelDb: Float, seconds: Int, side: Int, loop: Boolean, onEnd: () -> Unit) {
        if (!loop) onUi(onEnd)
    }

    override fun stop() = Unit

    override val canSetLevel: Boolean get() = false

    override val musicActive: Boolean get() = false
}
