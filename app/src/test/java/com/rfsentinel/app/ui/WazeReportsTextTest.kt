package com.rfsentinel.app.ui

import android.app.Application
import com.rfsentinel.app.online.WazePolice
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Waze row's "how long ago · how many reports" line (moved here from the removed List size test). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WazeReportsTextTest {
    @Test
    fun wazeRowSaysHowLongAgoAndHowManyReports() {
        val now = 1_700_000_000_000L
        fun r(published: Long?, thumbs: Int) = WazePolice.Report("a", 0.0, 0.0, published, null, null, thumbs, null)
        assertEquals("12 min ago · 3 reports", WazePolice.reportsText(r(now - 12 * 60_000, 2), now))
        assertEquals("just now · 1 report", WazePolice.reportsText(r(now - 20_000, 0), now))
        assertEquals("1 h 5 min ago · 1 report", WazePolice.reportsText(r(now - 65 * 60_000, 0), now))
        // No time from Waze: left out rather than a wrong "just now".
        assertEquals("2 reports", WazePolice.reportsText(r(null, 1), now))
        // A clock a little ahead of the phone's.
        assertEquals("just now · 1 report", WazePolice.reportsText(r(now + 30_000, 0), now))
    }
}
