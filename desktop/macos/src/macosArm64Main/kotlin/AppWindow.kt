@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.shell.Brand
import io.github.omegadestroyer.pairfree.shell.CloseAction
import io.github.omegadestroyer.pairfree.ui.DesktopApp
import io.github.omegadestroyer.pairfree.ui.Host
import io.github.omegadestroyer.pairfree.ui.Key
import io.github.omegadestroyer.pairfree.ui.SystemColors
import kotlinx.cinterop.CValue
import kotlinx.cinterop.useContents
import platform.AppKit.NSAppearance
import platform.AppKit.NSAppearanceNameAqua
import platform.AppKit.NSAppearanceNameDarkAqua
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSApplicationDelegateProtocol
import platform.AppKit.NSBackingStoreBuffered
import platform.AppKit.NSColor
import platform.AppKit.NSColorSpace
import platform.AppKit.NSEvent
import platform.AppKit.NSGraphicsContext
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuItem
import platform.AppKit.NSScreen
import platform.AppKit.NSTrackingActiveInKeyWindow
import platform.AppKit.NSTrackingArea
import platform.AppKit.NSTrackingInVisibleRect
import platform.AppKit.NSTrackingMouseEnteredAndExited
import platform.AppKit.NSTrackingMouseMoved
import platform.AppKit.NSView
import platform.AppKit.NSWindow
import platform.AppKit.NSWindowDelegateProtocol
import platform.AppKit.NSWindowStyleMaskClosable
import platform.AppKit.NSWindowStyleMaskMiniaturizable
import platform.AppKit.NSWindowStyleMaskResizable
import platform.AppKit.NSWindowStyleMaskTitled
import platform.Foundation.NSNotification
import platform.Foundation.NSMakeRect
import platform.Foundation.NSRect
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSTimer
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.concurrent.AtomicInt

/** The window and its view, touched on the main thread only. */
private object State {
    var app: DesktopApp? = null
    var window: NSWindow? = null
    var view: PairFreeView? = null
    var delegate: WindowDelegate? = null
    var appDelegate: AppDelegate? = null
    var statusItem: MacStatusItem? = null
    var frameTimer: NSTimer? = null
}

/** How often a page that animates is drawn again, as on Windows. */
private const val FRAME_SECONDS = 0.05

/** 1 while a redraw is waiting on the main queue; shared by every thread that asks for one. */
private val redrawScheduled = AtomicInt(0)

/** Asks for another frame, from any thread; requests that come before the frame is drawn make one frame. */
internal fun invalidate() {
    if (!redrawScheduled.compareAndSet(0, 1)) return
    dispatch_async(dispatch_get_main_queue()) {
        redrawScheduled.value = 0
        State.view?.needsDisplay = true
        State.statusItem?.update()
    }
}

/** Runs [block] on the main thread, where AppKit and IOBluetooth are used. */
internal fun runOnMain(block: () -> Unit) {
    dispatch_async(dispatch_get_main_queue()) { block() }
}

private fun NSScreen.visibleArea(): Frame = visibleFrame.useContents { Frame(origin.x, origin.y, size.width, size.height) }

/** The main screen's height, which the saved bounds count down from; null with no display attached. */
private fun mainScreenHeight(): Double? = (NSScreen.screens.firstOrNull() as? NSScreen)?.frame?.useContents { size.height }

/** Remembers where the window is, unless it is hidden or in the Dock. */
private fun saveBounds() {
    val window = State.window ?: return
    val settings = State.app?.settings ?: return
    if (!window.visible || window.miniaturized) return
    val height = mainScreenHeight() ?: return
    val bounds = boundsToSave(window.frame.useContents { Frame(origin.x, origin.y, size.width, size.height) }, height)
    if (settings.windowBounds != bounds) settings.windowBounds = bounds
}

/** Puts the window where the user last left it, when that place is still on a display. */
private fun restoreBounds(window: NSWindow, saved: List<Int>?) {
    val height = mainScreenHeight() ?: return
    val frame = frameToRestore(saved, height, NSScreen.screens.mapNotNull { (it as? NSScreen)?.visibleArea() }) ?: return
    window.setFrame(NSMakeRect(frame.x, frame.y, frame.width, frame.height), display = false)
}

/** Brings the window to the front, from the main thread. */
internal fun showMainWindow() {
    val window = State.window ?: return
    window.makeKeyAndOrderFront(null)
    NSApplication.sharedApplication.activateIgnoringOtherApps(true)
}

/** Dark mode and the accent colour the user chose in System Settings. Called on the main thread, where the frame is drawn. */
internal fun macSystemColors(): SystemColors {
    // While a view draws, the drawing appearance is that view's (the system's unless the app sets one).
    val dark = NSAppearance.currentDrawingAppearance.bestMatchFromAppearancesWithNames(listOf(NSAppearanceNameAqua, NSAppearanceNameDarkAqua)) == NSAppearanceNameDarkAqua
    val accent = NSColor.controlAccentColor.colorUsingColorSpace(NSColorSpace.sRGBColorSpace)
    val argb = if (accent == null) {
        0xFF007AFF.toInt()
    } else {
        fun byte(v: Double) = (v * 255.0 + 0.5).toInt().coerceIn(0, 255)
        (0xFF shl 24) or (byte(accent.redComponent) shl 16) or (byte(accent.greenComponent) shl 8) or byte(accent.blueComponent)
    }
    return SystemColors(accent = argb, night = dark)
}

/**
 * The view the shared screens draw into. Flipped, so y grows downwards as the toolkit's coordinates do; it passes the pointer,
 * the wheel and the keys to [DesktopApp].
 */
private class PairFreeView(frame: CValue<NSRect>) : NSView(frame) {
    private var tracking: NSTrackingArea? = null

    override fun isFlipped(): Boolean = true

    override fun acceptsFirstResponder(): Boolean = true

    override fun acceptsFirstMouse(event: NSEvent?): Boolean = true

    override fun drawRect(dirtyRect: CValue<NSRect>) {
        val app = State.app ?: return
        val cg = NSGraphicsContext.currentContext?.CGContext ?: return
        val (width, height) = bounds.useContents { size.width.toFloat() to size.height.toFloat() }
        app.render(MacCanvas(cg), width, height)
    }

    override fun updateTrackingAreas() {
        tracking?.let { removeTrackingArea(it) }
        val area = NSTrackingArea(
            rect = bounds,
            options = NSTrackingMouseMoved or NSTrackingMouseEnteredAndExited or NSTrackingActiveInKeyWindow or NSTrackingInVisibleRect,
            owner = this,
            userInfo = null,
        )
        addTrackingArea(area)
        tracking = area
        super.updateTrackingAreas()
    }

    override fun viewDidChangeEffectiveAppearance() {
        // Dark mode or the accent changed: the theme is read again on the next frame.
        needsDisplay = true
    }

    /** Where [event] happened, in the view's (flipped) points. */
    private fun at(event: NSEvent): Pair<Float, Float> =
        convertPoint(event.locationInWindow, fromView = null).useContents { x.toFloat() to y.toFloat() }

    override fun mouseMoved(event: NSEvent) {
        val (x, y) = at(event)
        State.app?.pointerMoved(x, y)
    }

    override fun mouseDragged(event: NSEvent) {
        val (x, y) = at(event)
        State.app?.pointerMoved(x, y)
    }

    override fun mouseExited(event: NSEvent) {
        State.app?.pointerLeft()
    }

    override fun mouseDown(event: NSEvent) {
        window?.makeFirstResponder(this)
        val (x, y) = at(event)
        State.app?.pointerDown(x, y)
    }

    override fun mouseUp(event: NSEvent) {
        val (x, y) = at(event)
        State.app?.pointerUp(x, y)
    }

    override fun scrollWheel(event: NSEvent) {
        // The app scrolls 48 points a line, positive down the page; a trackpad gives points, a wheel lines, both positive upwards.
        val dy = event.scrollingDeltaY
        if (dy == 0.0) return
        val lines = if (event.hasPreciseScrollingDeltas) -dy / 48.0 else -dy
        State.app?.wheel(lines.toFloat())
    }

    override fun keyDown(event: NSEvent) {
        val app = State.app ?: return
        val key = when (event.keyCode.toInt()) {
            51 -> Key.BACKSPACE
            117 -> Key.DELETE
            123 -> Key.LEFT
            124 -> Key.RIGHT
            115 -> Key.HOME
            119 -> Key.END
            36, 76 -> Key.ENTER
            53 -> Key.ESCAPE
            else -> null
        }
        if (key != null) {
            app.keyDown(key)
            return
        }
        val typed = event.characters.orEmpty()
        // Control characters and the function keys' private-use characters (arrows not handled above, F1...) are not text.
        val text = typed.filter { it >= ' ' && it != '\u007F' && it !in ''..'' }
        if (text.isEmpty()) {
            super.keyDown(event)
            return
        }
        text.forEach(app::keyChar)
    }
}

/**
 * The window. Its minimise button hides it to the menu bar item when the settings say so (Settings > when the window is
 * minimised), as the Windows tray does; otherwise it goes to the Dock as any window does.
 */
private class PairFreeWindow(contentRect: CValue<NSRect>, styleMask: ULong) :
    NSWindow(contentRect, styleMask, NSBackingStoreBuffered, false) {
    override fun miniaturize(sender: Any?) {
        if (State.app?.settings?.minimizeToTray == true && State.statusItem != null) {
            saveBounds()
            orderOut(null)
        } else {
            super.miniaturize(sender)
        }
    }
}

/**
 * The close button hides the window to the menu bar item, as the Linux tray does, unless the settings say to close the app
 * (Settings > when the window is closed). The window then comes back from the menu bar item or the Dock icon.
 */
private class WindowDelegate : NSObject(), NSWindowDelegateProtocol {
    override fun windowShouldClose(sender: NSWindow): Boolean {
        saveBounds()
        val toMenuBar = State.app?.settings?.closeAction != CloseAction.EXIT && State.statusItem != null
        if (!toMenuBar) {
            NSApplication.sharedApplication.terminate(null)
            return false
        }
        sender.orderOut(null)
        return false
    }
}

/** Clicking the Dock icon while the window is hidden brings it back. */
private class AppDelegate : NSObject(), NSApplicationDelegateProtocol {
    override fun applicationShouldHandleReopen(sender: NSApplication, hasVisibleWindows: Boolean): Boolean {
        if (!hasVisibleWindows) showMainWindow()
        return true
    }

    /** A hearing test still open turned the volume up: put it back, as Linux does when its window loop ends. */
    override fun applicationWillTerminate(notification: NSNotification) {
        saveBounds()
        MacSystemVolume.end()
    }
}

/** The menu bar's application menu, which macOS shows for every program: here only Quit (Cmd-Q) and Hide (Cmd-H). */
private fun mainMenu(): NSMenu {
    val bar = NSMenu()
    val appItem = NSMenuItem()
    bar.addItem(appItem)
    val appMenu = NSMenu(title = Brand.NAME)
    appMenu.addItemWithTitle("Hide ${Brand.NAME}", NSSelectorFromString("hide:"), "h")
    appMenu.addItem(NSMenuItem.separatorItem())
    appMenu.addItemWithTitle("Quit ${Brand.NAME}", NSSelectorFromString("terminate:"), "q")
    appItem.submenu = appMenu
    return bar
}

/**
 * Opens PairFree's window and runs AppKit's event loop until the program ends; it does not return, since AppKit ends the process.
 * [create] makes the app once the window exists, with the [Host] and a way to ask for a frame.
 */
fun runAppWindow(settingsPath: String, create: (Host, invalidate: () -> Unit) -> DesktopApp) {
    val application = NSApplication.sharedApplication
    // A bare program is a background one to macOS until it says otherwise: this gives it a Dock icon, a menu bar and key focus.
    application.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyRegular)
    application.mainMenu = mainMenu()

    val window = PairFreeWindow(
        NSMakeRect(0.0, 0.0, 840.0, 720.0),
        NSWindowStyleMaskTitled or NSWindowStyleMaskClosable or NSWindowStyleMaskMiniaturizable or NSWindowStyleMaskResizable,
    )
    window.title = Brand.NAME
    window.releasedWhenClosed = false
    window.minSize = platform.Foundation.NSMakeSize(520.0, 420.0)
    window.center()
    val view = PairFreeView(NSMakeRect(0.0, 0.0, 840.0, 720.0))
    window.contentView = view
    window.acceptsMouseMovedEvents = true
    val delegate = WindowDelegate()
    window.delegate = delegate
    State.window = window
    State.view = view
    State.delegate = delegate

    val host = MacHost(settingsPath)
    val app = create(host) { invalidate() }
    State.app = app
    State.statusItem = MacStatusItem(itemsProvider = { app.trayItems() }, tipProvider = { app.trayTip() })
    val appDelegate = AppDelegate()
    application.delegate = appDelegate
    State.appDelegate = appDelegate

    // A page that moves by itself (the fit test) is drawn again on a timer; nothing is drawn while the window is hidden.
    State.frameTimer = NSTimer.scheduledTimerWithTimeInterval(FRAME_SECONDS, repeats = true) {
        if (State.app?.animating == true && State.window?.visible == true) State.view?.needsDisplay = true
    }

    restoreBounds(window, app.settings.windowBounds)
    window.makeFirstResponder(view)
    when {
        !app.settings.startMinimized -> {
            window.makeKeyAndOrderFront(null)
            application.activateIgnoringOtherApps(true)
        }
        // Started minimised: the window waits behind the menu bar item, or in the Dock when the setting says so (or there is no item).
        app.settings.minimizeToTray && State.statusItem != null -> Unit
        else -> window.miniaturize(null)
    }
    State.app?.started()
    application.run()
}
