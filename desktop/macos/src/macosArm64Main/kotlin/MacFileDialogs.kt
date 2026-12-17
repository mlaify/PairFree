@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.omegadestroyer.pairfree.macos

import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString
import platform.AppKit.NSModalResponseOK
import platform.AppKit.NSOpenPanel
import platform.AppKit.NSSavePanel
import platform.Foundation.NSThread
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_sync

/**
 * The EQ profiles' open and save dialogs: AppKit's own panels, run modally on the main thread as the Host contract is
 * synchronous (the screens ask from a click, which is on the main thread already). Null or false on cancel or a file that cannot
 * be read or written, as on Windows and Linux.
 */
internal object MacFileDialogs {
    fun openText(): String? {
        val path = onMainSync {
            val panel = NSOpenPanel.openPanel()
            panel.canChooseFiles = true
            panel.canChooseDirectories = false
            panel.allowsMultipleSelection = false
            panel.title = "Open"
            if (panel.runModal() == NSModalResponseOK) panel.URL?.path else null
        } ?: return null
        return try {
            SystemFileSystem.source(Path(path)).buffered().use { it.readString() }
        } catch (_: Exception) {
            null
        }
    }

    fun saveText(name: String, text: String): Boolean {
        val path = onMainSync {
            val panel = NSSavePanel.savePanel()
            panel.nameFieldStringValue = name
            panel.canCreateDirectories = true
            // The panel itself asks before it replaces a file that is there.
            if (panel.runModal() == NSModalResponseOK) panel.URL?.path else null
        } ?: return false
        return try {
            SystemFileSystem.sink(Path(path)).buffered().use { it.writeString(text) }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Runs [block] on the main thread and waits for it: at once when already there, else through the main queue. */
    private fun <T> onMainSync(block: () -> T): T {
        if (NSThread.isMainThread) return block()
        var result: Result<T>? = null
        dispatch_sync(dispatch_get_main_queue()) { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
