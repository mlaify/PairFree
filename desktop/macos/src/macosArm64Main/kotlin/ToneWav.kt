package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.ui.TonePlayer
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** The tones' sample rate, and how many frames a tone takes to fade in and out (50 ms), so it does not click. */
internal const val TONE_RATE = 44100
internal const val TONE_FADE_FRAMES = 2205

/**
 * The loudest a tone is made, in dB below full scale. The tests play at the top system volume, where a tone near full scale
 * could hurt; theirs are quieter than this (the seal check's loudest is -24 dB), so the limit only catches a wrong table.
 */
internal const val TONE_MAX_DB = -20f

/** The size of the header [toneWav] puts before the samples. */
internal const val WAV_HEADER_BYTES = 44

/**
 * A steady tone as a WAV file in memory, which AVAudioPlayer plays: [hz] at [levelDb] below full scale ([TONE_MAX_DB] at the loudest) for [seconds], 16-bit
 * stereo, with the other channel silent when [side] is [TonePlayer.LEFT] or [TonePlayer.RIGHT]. The samples are the ones the
 * Linux and Windows players make.
 */
internal fun toneWav(hz: Float, levelDb: Float, seconds: Int, side: Int): ByteArray {
    val frames = TONE_RATE * seconds
    // A level that is not a number would get past min(): it plays as the limit too.
    val amplitude = 10.0.pow((if (levelDb <= TONE_MAX_DB) levelDb else TONE_MAX_DB) / 20.0)
    val fade = min(TONE_FADE_FRAMES, frames / 2)
    val data = frames * 4
    val out = ByteArray(WAV_HEADER_BYTES + data)

    fun text(at: Int, s: String) = s.forEachIndexed { i, c -> out[at + i] = c.code.toByte() }
    fun int32(at: Int, v: Int) = repeat(4) { out[at + it] = (v shr (8 * it)).toByte() }
    fun int16(at: Int, v: Int) = repeat(2) { out[at + it] = (v shr (8 * it)).toByte() }
    text(0, "RIFF"); int32(4, 36 + data); text(8, "WAVE")
    text(12, "fmt "); int32(16, 16); int16(20, 1 /* PCM */); int16(22, 2 /* channels */)
    int32(24, TONE_RATE); int32(28, TONE_RATE * 4); int16(32, 4 /* bytes a frame */); int16(34, 16 /* bits */)
    text(36, "data"); int32(40, data)

    for (i in 0 until frames) {
        val edge = if (fade == 0) 1.0 else min(1.0, min(i, frames - 1 - i).toDouble() / fade)
        val v = (amplitude * edge * sin(2 * PI * hz * i / TONE_RATE) * 32767.0).toInt()
        val at = WAV_HEADER_BYTES + 4 * i
        int16(at, if (side == TonePlayer.RIGHT) 0 else v)
        int16(at + 2, if (side == TonePlayer.LEFT) 0 else v)
    }
    return out
}
