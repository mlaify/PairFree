@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.coroutines.DelicateCoroutinesApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package io.github.omegadestroyer.pairfree.macos.app

import io.github.omegadestroyer.pairfree.bluetooth.EarbudsConnection
import io.github.omegadestroyer.pairfree.bluetooth.LinkStatus
import io.github.omegadestroyer.pairfree.brands.modelOf
import io.github.omegadestroyer.pairfree.eq.EqOpener
import io.github.omegadestroyer.pairfree.eq.Equalizer
import io.github.omegadestroyer.pairfree.macos.MacTransport
import io.github.omegadestroyer.pairfree.macos.macSystemColors
import io.github.omegadestroyer.pairfree.macos.runAppWindow
import io.github.omegadestroyer.pairfree.shell.Brand
import io.github.omegadestroyer.pairfree.shell.DesktopSettings
import io.github.omegadestroyer.pairfree.shell.DesktopStrings
import io.github.omegadestroyer.pairfree.ui.DesktopApp
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.posix.getenv
import kotlin.time.TimeSource

/**
 * The folder settings live in: ~/Library/Application Support/PairFree, or the folder PAIRFREE_SETTINGS_DIR names (a test run
 * that should not touch the user's own settings).
 */
private fun settingsFolder(): String {
    getenv("PAIRFREE_SETTINGS_DIR")?.toKString()?.takeIf(String::isNotBlank)?.let { return it }
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String
        ?: getenv("HOME")?.toKString()?.let { "$it/Library/Application Support" }
        ?: "."
    return "$support/${Brand.NAME}"
}

/**
 * The first start under this name copies the settings an earlier build kept as PairFree (the folder beside this one), so the
 * window's place, the look and the equalizer's texts carry over. The old file is left where it is.
 */
private fun bringOldSettings(folder: String, settingsPath: Path) {
    if (SystemFileSystem.exists(settingsPath)) return
    val old = Path(folder.substringBeforeLast('/'), Brand.UPSTREAM_NAME, "${Brand.UPSTREAM_NAME}.toml")
    if (folder.substringAfterLast('/') != Brand.NAME || !SystemFileSystem.exists(old)) return
    try {
        val text = SystemFileSystem.source(old).buffered().use { it.readString() }
        SystemFileSystem.sink(settingsPath).buffered().use { it.writeString(text) }
    } catch (_: Exception) {
        // Without the old settings the app starts as new.
    }
}

/**
 * With PAIRFREE_LOG=1 the connection's log (the channel opening, every frame sent and every packet understood) and what the
 * screen is told goes to the terminal, stamped with seconds since the start; otherwise nothing is printed.
 */
private val linkLog: ((String) -> Unit)? = if (getenv("PAIRFREE_LOG")?.toKString() == "1") {
    val start = TimeSource.Monotonic.markNow();
    { line: String -> println("${(start.elapsedNow().inWholeMilliseconds / 1000.0).toString().padEnd(7, '0')}  $line") }
} else {
    null
}

/** PairFree for macOS: the shared screens in an AppKit window, over IOBluetooth. Mirrors desktop/app's Linux Main.kt. */
fun main(@Suppress("UNUSED_PARAMETER") args: Array<String>) {
    val folder = settingsFolder()
    platform.posix.mkdir(folder, 0x1C0.convert() /* 0700 */)
    val settingsPath = Path(folder, DesktopSettings.FILE_NAME)
    bringOldSettings(folder, settingsPath)
    val settings = DesktopSettings(settingsPath)
    runAppWindow(settingsPath.toString()) { host, invalidate ->
        // One thread for the connection, as on Android where it is the main thread's: EarbudsConnection and Equalizer are not thread
        // safe. The main thread runs AppKit's run loop, which IOBluetooth delivers its events on.
        val scope = CoroutineScope(newSingleThreadContext("pairfree") + SupervisorJob())
        val transport = MacTransport()
        val connection = EarbudsConnection(scope, transport, MacTransport.platform, log = linkLog)
        io.github.omegadestroyer.pairfree.brands.WmKeys.store = settings
        val equalizer = Equalizer(settings, scope, { frames -> connection.sendEq(frames) }, { DesktopStrings(settings.language).text("eq_imported_name") })
        val opener = EqOpener(connection, equalizer, scope)
        val app = DesktopApp(connection, equalizer, settings, host, ::macSystemColors, invalidate) { block -> scope.launch { block() } }
        scope.launch {
            combine(connection.status, connection.state) { s, e -> s to e }.collect { (status, state) ->
                // The equalizer opens for the connected earbuds as Android's screens open it, and a new channel gets the curve this computer last set.
                val device = (status as? LinkStatus.Connected)?.device
                if (device != null) opener.open(device, modelOf(device, state))
                linkLog?.invoke("screen: ${status::class.simpleName}, ${state.values.size} value(s); redraw asked")
                invalidate()
            }
        }
        scope.launch { connection.status.collect { if (it is LinkStatus.Connected) equalizer.channelOpened(it.device.address) } }
        scope.launch { equalizer.state.collect { invalidate() } }
        // Refresh the Bluetooth pairings while PairFree runs.
        CoroutineScope(Dispatchers.Default + SupervisorJob()).launch {
            while (true) {
                app.setDevices(transport.devices())
                delay(10_000)
            }
        }
        app
    }
}
