package io.github.omegadestroyer.pairfree.macos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MacWindowBoundsTest {
    /** A 1512 x 982 main screen whose menu bar takes the top 38 points. */
    private val mainHeight = 982.0
    private val main = Frame(0.0, 0.0, 1512.0, 944.0)

    @Test
    fun savedBoundsCountDownFromTheTopOfTheMainScreen() {
        assertEquals(listOf(100, 62, 840, 720), boundsToSave(Frame(100.0, 200.0, 840.0, 720.0), mainHeight))
    }

    @Test
    fun whatWasSavedComesBackAsTheSameFrame() {
        val frame = Frame(100.0, 200.0, 840.0, 720.0)
        assertEquals(frame, frameToRestore(boundsToSave(frame, mainHeight), mainHeight, listOf(main)))
    }

    @Test
    fun nothingSavedOrTooSmallGivesNoFrame() {
        assertNull(frameToRestore(null, mainHeight, listOf(main)))
        assertNull(frameToRestore(listOf(100, 62, 840), mainHeight, listOf(main)))
        assertNull(frameToRestore(listOf(100, 62, 300, 720), mainHeight, listOf(main)))
        assertNull(frameToRestore(listOf(100, 62, 840, 200), mainHeight, listOf(main)))
    }

    @Test
    fun aWindowLeftOnADisplayThatIsGoneGivesNoFrame() {
        val onSecondDisplay = boundsToSave(Frame(2000.0, 200.0, 840.0, 720.0), mainHeight)
        assertNull(frameToRestore(onSecondDisplay, mainHeight, listOf(main)))
        val second = Frame(1512.0, 0.0, 1920.0, 1080.0)
        assertEquals(Frame(2000.0, 200.0, 840.0, 720.0), frameToRestore(onSecondDisplay, mainHeight, listOf(main, second)))
    }

    @Test
    fun aTitleBarAboveOrBelowEveryScreenGivesNoFrame() {
        assertNull(frameToRestore(listOf(100, -400, 840, 720), mainHeight, listOf(main)))
        assertNull(frameToRestore(listOf(100, 970, 840, 720), mainHeight, listOf(main)))
    }
}
