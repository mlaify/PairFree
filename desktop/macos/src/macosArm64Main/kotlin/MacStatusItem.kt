@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.ui.TrayItem
import kotlinx.cinterop.ObjCAction
import platform.AppKit.NSControlStateValueOff
import platform.AppKit.NSControlStateValueOn
import platform.AppKit.NSImage
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuDelegateProtocol
import platform.AppKit.NSMenuItem
import platform.AppKit.NSStatusBar
import platform.AppKit.NSStatusItem
import platform.AppKit.NSVariableStatusItemLength
import platform.Foundation.NSSelectorFromString
import platform.darwin.NSObject

/**
 * PairFree's item in the menu bar, macOS' counterpart of the Windows and Linux tray icons: the earbuds' icon, their batteries
 * as its tooltip, and the shared tray menu ([io.github.omegadestroyer.pairfree.ui.DesktopApp.trayItems]), built afresh each time
 * it opens so it shows what the earbuds report now. Main thread only.
 */
internal class MacStatusItem(
    private val itemsProvider: () -> List<TrayItem>,
    private val tipProvider: () -> String,
) {
    private val item: NSStatusItem = NSStatusBar.systemStatusBar.statusItemWithLength(NSVariableStatusItemLength)
    private val menu = NSMenu(title = io.github.omegadestroyer.pairfree.shell.Brand.NAME)
    private val handler = Handler()

    init {
        val button = item.button
        val image = NSImage.imageWithSystemSymbolName("earbuds", accessibilityDescription = io.github.omegadestroyer.pairfree.shell.Brand.NAME)
        if (image != null) {
            // A template image takes the menu bar's own colour, light or dark.
            image.template = true
            button?.image = image
        } else {
            button?.title = io.github.omegadestroyer.pairfree.shell.Brand.NAME
        }
        menu.autoenablesItems = false
        menu.delegate = handler
        item.menu = menu
        update()
    }

    /** The earbuds or their batteries changed: the tooltip follows. The menu is rebuilt when it opens. */
    fun update() {
        item.button?.toolTip = tipProvider()
    }

    private fun fill(into: NSMenu, items: List<TrayItem>) {
        for (entry in items) when (entry) {
            is TrayItem.Action -> into.addItem(action(entry))
            is TrayItem.Info -> into.addItem(NSMenuItem(title = entry.text, action = null, keyEquivalent = "").apply { enabled = false })
            is TrayItem.Submenu -> {
                val sub = NSMenu(title = entry.text).apply { autoenablesItems = false }
                entry.items.forEach { sub.addItem(action(it)) }
                into.addItem(NSMenuItem(title = entry.text, action = null, keyEquivalent = "").apply { submenu = sub })
            }
            TrayItem.Separator -> into.addItem(NSMenuItem.separatorItem())
        }
    }

    private fun action(entry: TrayItem.Action): NSMenuItem {
        handler.actions += entry.run
        return NSMenuItem(title = entry.text, action = NSSelectorFromString("run:"), keyEquivalent = "").apply {
            target = handler
            setTag((handler.actions.size - 1).toLong())
            enabled = entry.enabled
            state = if (entry.checked) NSControlStateValueOn else NSControlStateValueOff
        }
    }

    /** Builds the menu as it opens and runs what is picked in it. */
    private inner class Handler : NSObject(), NSMenuDelegateProtocol {
        /** The current menu's actions, by the tag of their item. */
        val actions = mutableListOf<() -> Unit>()

        override fun menuNeedsUpdate(menu: NSMenu) {
            menu.removeAllItems()
            actions.clear()
            fill(menu, itemsProvider())
        }

        @ObjCAction
        fun run(sender: NSMenuItem) {
            actions.getOrNull(sender.tag.toInt())?.invoke()
        }
    }
}
