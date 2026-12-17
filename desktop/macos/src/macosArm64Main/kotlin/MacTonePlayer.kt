@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.ui.TonePlayer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.AVFAudio.AVAudioPlayer
import platform.Foundation.NSData
import platform.Foundation.create
import kotlin.concurrent.AtomicInt

/**
 * Tones for the hearing, fit and seal tests: a WAV made in memory ([toneWav]) and played by AVAudioPlayer on the main thread,
 * to the Mac's default output. The tests' levels mean something only at a known volume, which [MacSystemVolume] sets and puts
 * back; where the output has no volume to set, [canSetLevel] is false and the screens do not start a test.
 */
internal class MacTonePlayer(
    private val scope: CoroutineScope,
    private val runOnUi: (() -> Unit) -> Unit,
) : TonePlayer {
    private val generation = AtomicInt(0)

    /** The tone that is playing; the main thread's. */
    private var player: AVAudioPlayer? = null

    override val musicActive: Boolean get() = MacSystemVolume.musicActive()

    override val canSetLevel: Boolean get() = MacSystemVolume.canSet

    /**
     * True once another program started to play during a test: the volume is back where it was and the rest of the test is
     * silent, since its levels would mean nothing and the other sound must not play at the top volume. The main thread's.
     */
    private var interrupted = false

    override fun begin() {
        interrupted = false
        MacSystemVolume.begin()
        MacSystemVolume.watchOtherSound {
            // The volume first: that is what makes the other sound too loud.
            MacSystemVolume.end()
            interrupted = true
            generation.incrementAndGet()
            silence()
        }
    }

    override fun end() {
        stop()
        MacSystemVolume.watchOtherSound(null)
        MacSystemVolume.end()
        interrupted = false
    }

    override fun stop() {
        val now = generation.incrementAndGet()
        // The tone of a later play() is left alone: this runs after it when stop() and play() come from another thread.
        runOnUi { if (generation.value == now) silence() }
    }

    override fun play(hz: Float, levelDb: Float, seconds: Int, side: Int, loop: Boolean, onEnd: () -> Unit) {
        val mine = generation.incrementAndGet()
        scope.launch {
            val wav = toneWav(hz, levelDb, seconds, side)
            runOnUi {
                if (generation.value != mine || interrupted) return@runOnUi
                silence()
                val tone = AVAudioPlayer(data = wav.toNSData(), error = null)
                tone.numberOfLoops = if (loop) -1 else 0
                // A tone that could not be played is not reported as played out: the test would take it for unheard.
                if (!tone.prepareToPlay() || !tone.play()) return@runOnUi
                player = tone
                if (!loop) {
                    scope.launch {
                        delay(seconds * 1000L + TAIL_MS)
                        runOnUi { if (generation.value == mine) { silence(); onEnd() } }
                    }
                }
            }
        }
    }

    private fun silence() {
        player?.stop()
        player = null
    }

    private fun ByteArray.toNSData(): NSData = usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

    private companion object {
        /** What the output still holds after the last sample is handed over. */
        const val TAIL_MS = 100L
    }
}
