package io.github.omegadestroyer.pairfree.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class SilenceWatchTest {
    private val clock = TestTimeSource()
    private val watch = SilenceWatch(5.seconds, clock)

    @Test
    fun aChannelThatStaysSilentIsReportedAfterTheWait() {
        val open = Any()
        assertEquals(5.seconds, watch.follow(open))
        clock += 4.seconds
        assertNull(watch.follow(open))
        assertFalse(watch.silent(nothingRead = true))
        clock += 1.seconds
        assertTrue(watch.silent(nothingRead = true))
    }

    @Test
    fun anythingReadClearsIt() {
        watch.follow(Any())
        clock += 10.seconds
        assertFalse(watch.silent(nothingRead = false))
    }

    @Test
    fun noChannelIsNeverSilent() {
        assertFalse(watch.silent(nothingRead = true))
        watch.follow(Any())
        clock += 10.seconds
        assertNull(watch.follow(null))
        assertFalse(watch.silent(nothingRead = true))
    }

    @Test
    fun aNewChannelStartsTheWaitAgain() {
        watch.follow(Any())
        clock += 10.seconds
        assertEquals(5.seconds, watch.follow(Any()))
        assertFalse(watch.silent(nothingRead = true))
        clock += 5.seconds
        assertTrue(watch.silent(nothingRead = true))
    }
}
