@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.shell.PathCommand
import io.github.omegadestroyer.pairfree.ui.Canvas
import io.github.omegadestroyer.pairfree.ui.Font
import io.github.omegadestroyer.pairfree.ui.TextWidthCache
import kotlinx.cinterop.useContents
import platform.AppKit.NSColor
import platform.AppKit.NSFont
import platform.AppKit.NSFontAttributeName
import platform.AppKit.NSFontWeightBold
import platform.AppKit.NSFontWeightRegular
import platform.AppKit.NSForegroundColorAttributeName
import platform.AppKit.drawAtPoint
import platform.AppKit.size
import platform.CoreGraphics.CGContextAddCurveToPoint
import platform.CoreGraphics.CGContextAddEllipseInRect
import platform.CoreGraphics.CGContextAddLineToPoint
import platform.CoreGraphics.CGContextAddPath
import platform.CoreGraphics.CGContextBeginPath
import platform.CoreGraphics.CGContextClipToRect
import platform.CoreGraphics.CGContextClosePath
import platform.CoreGraphics.CGContextDrawPath
import platform.CoreGraphics.CGContextFillPath
import platform.CoreGraphics.CGContextMoveToPoint
import platform.CoreGraphics.CGContextRef
import platform.CoreGraphics.CGContextRestoreGState
import platform.CoreGraphics.CGContextSaveGState
import platform.CoreGraphics.CGContextScaleCTM
import platform.CoreGraphics.CGContextSetLineCap
import platform.CoreGraphics.CGContextSetLineJoin
import platform.CoreGraphics.CGContextSetLineWidth
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGContextSetRGBStrokeColor
import platform.CoreGraphics.CGContextStrokePath
import platform.CoreGraphics.CGContextTranslateCTM
import platform.CoreGraphics.CGLineCap
import platform.CoreGraphics.CGLineJoin
import platform.CoreGraphics.CGPathCreateWithRoundedRect
import platform.CoreGraphics.CGPathDrawingMode
import platform.CoreGraphics.CGPathRelease
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSAttributedString
import platform.Foundation.create
import kotlin.math.abs
import kotlin.math.min

/**
 * The toolkit's canvas on CoreGraphics, with text measured and drawn by AppKit's string drawing (CoreText underneath). It draws into
 * the context of a flipped view, so y grows downwards as the toolkit expects. Coordinates are points: AppKit applies the display's
 * scale (2 on a Retina screen) itself, so the canvas never sees device pixels and [scale] stays 1.
 */
internal class MacCanvas(private val cg: CGContextRef) : Canvas {
    private var clips = 0

    private fun channel(color: Int, shift: Int): Double = ((color ushr shift) and 0xFF) / 255.0

    private fun fill(color: Int) = CGContextSetRGBFillColor(cg, channel(color, 16), channel(color, 8), channel(color, 0), channel(color, 24))

    private fun stroke(color: Int) = CGContextSetRGBStrokeColor(cg, channel(color, 16), channel(color, 8), channel(color, 0), channel(color, 24))

    private fun roundCaps() {
        CGContextSetLineCap(cg, CGLineCap.kCGLineCapRound)
        CGContextSetLineJoin(cg, CGLineJoin.kCGLineJoinRound)
    }

    /** A rounded rectangle as the current path; CoreGraphics refuses a radius over half a side, so it is kept under that. */
    private fun roundRect(x: Float, y: Float, w: Float, h: Float, radius: Float) {
        if (w <= 0f || h <= 0f) return
        val r = min(radius, min(w, h) / 2f).coerceAtLeast(0f).toDouble()
        val path = CGPathCreateWithRoundedRect(CGRectMake(x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble()), r, r, null)
        CGContextBeginPath(cg)
        CGContextAddPath(cg, path)
        CGPathRelease(path)
    }

    override fun fillRoundRect(x: Float, y: Float, w: Float, h: Float, radius: Float, color: Int) {
        if (w <= 0f || h <= 0f) return
        roundRect(x, y, w, h, radius)
        fill(color)
        CGContextFillPath(cg)
    }

    override fun strokeRoundRect(x: Float, y: Float, w: Float, h: Float, radius: Float, color: Int, width: Float) {
        if (w <= 0f || h <= 0f) return
        roundRect(x, y, w, h, radius)
        stroke(color)
        CGContextSetLineWidth(cg, width.toDouble())
        roundCaps()
        CGContextStrokePath(cg)
    }

    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float) {
        CGContextBeginPath(cg)
        CGContextMoveToPoint(cg, x1.toDouble(), y1.toDouble())
        CGContextAddLineToPoint(cg, x2.toDouble(), y2.toDouble())
        stroke(color)
        CGContextSetLineWidth(cg, width.toDouble())
        roundCaps()
        CGContextStrokePath(cg)
    }

    override fun fillCircle(cx: Float, cy: Float, r: Float, color: Int) {
        CGContextBeginPath(cg)
        CGContextAddEllipseInRect(cg, CGRectMake((cx - r).toDouble(), (cy - r).toDouble(), (2 * r).toDouble(), (2 * r).toDouble()))
        fill(color)
        CGContextFillPath(cg)
    }

    private fun attributed(text: String, font: Font, color: Int?): NSAttributedString {
        val attributes = mutableMapOf<Any?, Any?>(NSFontAttributeName to nsFont(font))
        if (color != null) {
            attributes[NSForegroundColorAttributeName] =
                NSColor.colorWithSRGBRed(channel(color, 16), channel(color, 8), channel(color, 0), channel(color, 24))
        }
        return NSAttributedString.create(string = text, attributes = attributes)
    }

    override fun text(text: String, x: Float, y: Float, font: Font, color: Int) {
        if (text.isEmpty()) return
        // In a flipped view the point is the top left of the line box, which is what the toolkit gives.
        attributed(text, font, color).drawAtPoint(CGPointMake(x.toDouble(), y.toDouble()))
    }

    override fun textWidth(text: String, font: Font): Float {
        if (text.isEmpty()) return 0f
        return widths.width(text, font, 1f) { attributed(text, font, null).size().useContents { width.toFloat() } }
    }

    override fun lineHeight(font: Font): Float = font.size * 1.4f

    override fun path(commands: List<PathCommand>, x: Float, y: Float, scale: Float, mirror: Boolean, boxWidth: Float, fill: Int?, stroke: Int?, strokeWidth: Float) {
        if (fill == null && stroke == null) return
        CGContextSaveGState(cg)
        CGContextTranslateCTM(cg, (if (mirror) x + boxWidth else x).toDouble(), y.toDouble())
        CGContextScaleCTM(cg, (if (mirror) -scale else scale).toDouble(), scale.toDouble())
        CGContextBeginPath(cg)
        for (command in commands) when (command) {
            is PathCommand.MoveTo -> CGContextMoveToPoint(cg, command.x.toDouble(), command.y.toDouble())
            is PathCommand.LineTo -> CGContextAddLineToPoint(cg, command.x.toDouble(), command.y.toDouble())
            is PathCommand.CubicTo -> CGContextAddCurveToPoint(
                cg,
                command.x1.toDouble(),
                command.y1.toDouble(),
                command.x2.toDouble(),
                command.y2.toDouble(),
                command.x.toDouble(),
                command.y.toDouble(),
            )
            PathCommand.Close -> CGContextClosePath(cg)
        }
        if (fill != null) fill(fill)
        if (stroke != null) {
            stroke(stroke)
            CGContextSetLineWidth(cg, (strokeWidth / abs(scale)).toDouble())
            roundCaps()
        }
        val mode = when {
            fill != null && stroke != null -> CGPathDrawingMode.kCGPathFillStroke
            fill != null -> CGPathDrawingMode.kCGPathFill
            else -> CGPathDrawingMode.kCGPathStroke
        }
        CGContextDrawPath(cg, mode)
        CGContextRestoreGState(cg)
    }

    override fun pushClip(x: Float, y: Float, w: Float, h: Float) {
        CGContextSaveGState(cg)
        CGContextClipToRect(cg, CGRectMake(x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble()))
        clips++
    }

    override fun popClip() {
        if (clips == 0) return
        CGContextRestoreGState(cg)
        clips--
    }

    override fun close() {
        // A clip left open by a screen must not outlive the frame.
        while (clips > 0) popClip()
    }

    private companion object {
        val widths = TextWidthCache()

        /** Made once per role and size: the system font, its bold, and the system's monospaced font. */
        val fonts = HashMap<Font, NSFont>()

        fun nsFont(font: Font): NSFont = fonts.getOrPut(font) {
            val size = font.size.toDouble()
            val weight = if (font.bold) NSFontWeightBold else NSFontWeightRegular
            if (font.mono) NSFont.monospacedSystemFontOfSize(size, weight) else NSFont.systemFontOfSize(size, weight)
        }
    }
}
