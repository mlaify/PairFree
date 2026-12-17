package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.ui.TonePlayer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ToneWavTest {
    private fun ByteArray.int32(at: Int) = (0 until 4).fold(0) { v, i -> v or ((this[at + i].toInt() and 0xFF) shl (8 * i)) }
    private fun ByteArray.int16(at: Int) = ((this[at].toInt() and 0xFF) or (this[at + 1].toInt() shl 8)).toShort().toInt()
    private fun ByteArray.tag(at: Int) = decodeToString(at, at + 4)
    private fun ByteArray.left(frame: Int) = int16(WAV_HEADER_BYTES + 4 * frame)
    private fun ByteArray.right(frame: Int) = int16(WAV_HEADER_BYTES + 4 * frame + 2)
    private val frames = TONE_RATE

    @Test
    fun theHeaderDescribesSixteenBitStereoAtTheTonesRate() {
        val wav = toneWav(1000f, -20f, 1, TonePlayer.BOTH)
        assertEquals(WAV_HEADER_BYTES + frames * 4, wav.size)
        assertEquals("RIFF", wav.tag(0))
        assertEquals(wav.size - 8, wav.int32(4))
        assertEquals("WAVE", wav.tag(8))
        assertEquals("fmt ", wav.tag(12))
        assertEquals(16, wav.int32(16))
        assertEquals(1, wav.int16(20))
        assertEquals(2, wav.int16(22))
        assertEquals(TONE_RATE, wav.int32(24))
        assertEquals(TONE_RATE * 4, wav.int32(28))
        assertEquals(4, wav.int16(32))
        assertEquals(16, wav.int16(34))
        assertEquals("data", wav.tag(36))
        assertEquals(frames * 4, wav.int32(40))
    }

    @Test
    fun theLevelIsDecibelsBelowFullScale() {
        // 20 dB down is a tenth of full scale; 0 dB reaches it without wrapping round.
        val quiet = toneWav(1000f, -20f, 1, TonePlayer.BOTH)
        val peak = (0 until frames).maxOf { abs(quiet.left(it)) }
        assertTrue(peak in 3270..3277, "peak $peak")
        val full = toneWav(1000f, 0f, 1, TonePlayer.BOTH)
        assertTrue((0 until frames).maxOf { abs(full.left(it)) } in 32700..32767)
    }

    @Test
    fun oneSideLeavesTheOtherSilent() {
        val left = toneWav(1000f, -10f, 1, TonePlayer.LEFT)
        assertTrue((0 until frames).all { left.right(it) == 0 })
        assertTrue((0 until frames).any { left.left(it) != 0 })
        val right = toneWav(1000f, -10f, 1, TonePlayer.RIGHT)
        assertTrue((0 until frames).all { right.left(it) == 0 })
        assertTrue((0 until frames).any { right.right(it) != 0 })
        val both = toneWav(1000f, -10f, 1, TonePlayer.BOTH)
        assertTrue((0 until frames).all { both.left(it) == both.right(it) })
    }

    @Test
    fun theToneFadesInAndOut() {
        val wav = toneWav(1000f, 0f, 1, TonePlayer.BOTH)
        assertEquals(0, wav.left(0))
        assertEquals(0, wav.left(frames - 1))
        // Within the first 5 ms the fade has let through a tenth of the level at most.
        assertTrue((0 until TONE_FADE_FRAMES / 10).all { abs(wav.left(it)) <= 3277 })
        // Past the fade the tone is at its level.
        assertTrue((TONE_FADE_FRAMES until TONE_FADE_FRAMES + 100).maxOf { abs(wav.left(it)) } > 32000)
    }

    @Test
    fun theFrequencyIsTheOneAsked() {
        // 441 Hz at 44100 Hz is 100 frames a cycle: one upward zero crossing each 100 frames, away from the fades.
        val wav = toneWav(441f, 0f, 1, TonePlayer.BOTH)
        val crossings = (10000 until 20000).count { wav.left(it - 1) < 0 && wav.left(it) >= 0 }
        assertEquals(100, crossings)
    }
}
