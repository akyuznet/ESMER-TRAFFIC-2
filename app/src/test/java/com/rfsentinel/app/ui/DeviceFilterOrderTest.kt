package com.rfsentinel.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceFilterOrderTest {
    @Test
    fun theMainScreenOrderListsEveryFilterOnce() {
        // ESMER-TRAFFIC2 leaves the Cells filter out while the cell network features are off.
        val expected = DeviceFilter.entries.filter { (com.rfsentinel.app.util.Prefs.CELL_NETWORK || it != DeviceFilter.CELLS) &&
            (com.rfsentinel.app.util.Prefs.WIFI || it !in DeviceFilter.WIFI_ONLY) && (com.rfsentinel.app.util.Prefs.BLUETOOTH || it != DeviceFilter.BLE) &&
            (com.rfsentinel.app.util.Prefs.SDR || (it != DeviceFilter.RADIO && it != DeviceFilter.TALKGROUPS)) &&
            (com.rfsentinel.app.util.Prefs.AIRCRAFT || it != DeviceFilter.AIRCRAFT) }
        assertEquals(expected.toSet(), DeviceFilter.MAIN_ORDER.toSet())
        assertEquals(expected.size, DeviceFilter.MAIN_ORDER.size)
    }
}
