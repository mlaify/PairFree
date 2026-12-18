package io.github.omegadestroyer.pairfree.macos

import kotlin.math.roundToInt

/** A rectangle in AppKit's screen points: the origin is its bottom-left corner and y grows upwards. */
internal data class Frame(val x: Double, val y: Double, val width: Double, val height: Double)

/** The smallest window the app allows, in points. */
internal const val MIN_WINDOW_WIDTH = 520.0
internal const val MIN_WINDOW_HEIGHT = 420.0

/** How much of the title bar has to be on a screen for the window to be within reach, in points. */
private const val REACH_WIDTH = 100.0
private const val REACH_HEIGHT = 40.0

/**
 * The window's frame as the settings keep it: x, y, width, height with y counted down from the top of the main screen, as on
 * Windows and Linux. [mainHeight] is the main screen's height.
 */
internal fun boundsToSave(frame: Frame, mainHeight: Double): List<Int> =
    listOf(frame.x.roundToInt(), (mainHeight - frame.y - frame.height).roundToInt(), frame.width.roundToInt(), frame.height.roundToInt())

/**
 * The frame the settings' [saved] bounds give, or null when they are not four numbers, are smaller than the window may be, or
 * would leave the title bar out of reach on every one of [screens] (a display that is no longer attached).
 */
internal fun frameToRestore(saved: List<Int>?, mainHeight: Double, screens: List<Frame>): Frame? {
    if (saved == null || saved.size != 4) return null
    val (x, top, width, height) = saved.map { it.toDouble() }
    if (width < MIN_WINDOW_WIDTH || height < MIN_WINDOW_HEIGHT) return null
    val frame = Frame(x, mainHeight - top - height, width, height)
    val titleTop = frame.y + frame.height
    val reachable = screens.any { s ->
        val overlap = minOf(frame.x + frame.width, s.x + s.width) - maxOf(frame.x, s.x)
        overlap >= REACH_WIDTH && titleTop <= s.y + s.height && titleTop - REACH_HEIGHT >= s.y
    }
    return frame.takeIf { reachable }
}
