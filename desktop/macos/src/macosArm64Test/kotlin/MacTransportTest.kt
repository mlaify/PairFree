package io.github.omegadestroyer.pairfree.macos

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacTransportTest {
    @Test
    fun bluetoothIsOnOnlyWhenTheControllerSaysSo() {
        assertTrue(bluetoothPowered(1))
        assertFalse(bluetoothPowered(0))
        // 2 is "unavailable": no controller that can be used.
        assertFalse(bluetoothPowered(2))
    }

    @Test
    fun noControllerObjectIsNotReportedAsSwitchedOff() {
        assertTrue(bluetoothPowered(null))
    }
}
