package com.rfsentinel.app.ui

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.rfsentinel.app.R
import com.rfsentinel.app.data.DetectionEntity
import com.rfsentinel.app.online.WazePolice
import com.rfsentinel.app.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings › Appearance › List size: what each size shows in the match history, and sizes switching back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ListSizeTest {
    private lateinit var activity: AppCompatActivity
    private lateinit var parent: FrameLayout

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).create().get()
        activity.setTheme(R.style.Theme_RFSentinel)
        parent = FrameLayout(activity)
    }

    @Test
    fun historyDenseMergesTheLines() {
        val a = DetectionAdapter({}).apply { size = Prefs.ListSize.DENSE }
        a.submitList(listOf(DetectionEntity(mac = "WAZE abc123", label = "Police reported", category = "POLICE_REPORT",
            confidence = 90, rssi = 0, timestamp = 1_700_000_000_000L, source = "ONLINE")))
        val h = a.onCreateViewHolder(parent, 0)
        a.onBindViewHolder(h, 0)
        assertEquals(View.GONE, h.binding.macText.visibility)
        assertTrue(h.binding.metaText.text.toString().startsWith("WAZE abc123"))
        a.size = Prefs.ListSize.REGULAR
        a.onBindViewHolder(h, 0)
        assertEquals(View.VISIBLE, h.binding.macText.visibility)
        assertFalse(h.binding.metaText.text.toString().startsWith("WAZE abc123"))
    }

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
