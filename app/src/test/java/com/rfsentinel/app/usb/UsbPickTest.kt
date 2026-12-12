package com.rfsentinel.app.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbPickTest {

    @Test
    fun theSavedAdapterOrNothingAutoTakesTheFirst() {
        val plugged = listOf("0bda:2838", "1d50:6089") // an RTL-SDR and a HackRF
        assertEquals("0bda:2838", UsbPick.choose(plugged, null) { it })
        assertEquals("1d50:6089", UsbPick.choose(plugged, "1d50:6089") { it })
        // The picked one is unplugged: wait for it, never fall back to another.
        assertNull(UsbPick.choose(plugged, "0bda:2832") { it })
    }
}
