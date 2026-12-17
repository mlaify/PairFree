package io.github.omegadestroyer.pairfree.ui

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Tells when earbuds whose control channel is open have reported nothing at all for [wait]: some accept the channel and then
 * ignore every request (a Soundcore P30i does while another phone or computer holds it and has played sound), which would
 * otherwise read as "Reading the earbuds…" for ever. It only watches; nothing is sent because of it.
 */
internal class SilenceWatch(private val wait: Duration = WAIT, private val clock: TimeSource = TimeSource.Monotonic) {
    private var channel: Any? = null
    private var openedAt: TimeMark? = null

    /**
     * The open channel as the screen sees it now: the [io.github.omegadestroyer.pairfree.bluetooth.LinkStatus.Connected] of the
     * connection (a new one each time a channel opens), or null while none is open. Returns how long to wait before the screen
     * should look again when a channel has just opened, else null.
     */
    fun follow(open: Any?): Duration? {
        if (open === channel) return null
        channel = open
        openedAt = open?.let { clock.markNow() }
        return if (open != null) wait else null
    }

    /** True once the open channel has been silent for [wait]: [nothingRead] is whether the earbuds have reported nothing yet. */
    fun silent(nothingRead: Boolean): Boolean {
        val since = openedAt ?: return false
        return nothingRead && since.elapsedNow() >= wait
    }

    companion object {
        /** Earbuds that answer do so within a second; a few seconds more covers a slow first reply. */
        val WAIT = 5.seconds
    }
}
