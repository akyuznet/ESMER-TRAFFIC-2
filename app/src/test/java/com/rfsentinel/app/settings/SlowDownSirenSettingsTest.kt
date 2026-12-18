package com.rfsentinel.app.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.rfsentinel.app.alpr.UpcomingAlerts.Close.Source
import com.rfsentinel.app.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Settings > Slow down siren for: which kinds of spot sound the loud close warning. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SlowDownSirenSettingsTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(root)
        return out
    }

    @Test
    fun camerasAndPoliceAreOnAndSchoolZonesOffByDefault() {
        assertEquals(setOf(Source.SPEED_CAMERA, Source.RED_LIGHT_CAMERA, Source.WAZE_POLICE), Prefs.closeWarningSources(ctx))
        Prefs.setCloseWarningFor(ctx, Source.SCHOOL_ZONE, true)
        Prefs.setCloseWarningFor(ctx, Source.SPEED_CAMERA, false)
        assertEquals(setOf(Source.RED_LIGHT_CAMERA, Source.WAZE_POLICE, Source.SCHOOL_ZONE), Prefs.closeWarningSources(ctx))
        assertTrue("the master switch is its own setting", Prefs.closeWarning(ctx))
    }

    @Test
    fun fourSwitchesUnderTheLoudWarningFollowItsMasterSwitch() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val views = allViews(activity.window.decorView)
        val master = views.filterIsInstance<SwitchMaterial>().single { it.text == "Loud warning if speeding 5 s before a camera or police" }
        val label = views.filterIsInstance<TextView>().single { it.text == "Slow down siren for" }
        // The label's row (with its ⓘ), then the four switches, right under the master switch's row.
        val section = master.parent.parent as ViewGroup
        val labelRow = label.parent as View
        val at = section.indexOfChild(labelRow)
        assertEquals(section.indexOfChild(master.parent as View) + 1, at)
        val rows = (1..4).map { section.getChildAt(at + it) as SwitchMaterial }
        assertEquals(listOf("Speed cameras", "Red-light cameras", "Waze police", "School zones"), rows.map { it.text.toString() })
        assertEquals(listOf(true, true, true, false), rows.map { it.isChecked })
        assertTrue(rows.all { it.isEnabled })

        rows[3].isChecked = true
        assertTrue(Prefs.closeWarningFor(ctx, Source.SCHOOL_ZONE))
        rows[0].isChecked = false
        assertFalse(Prefs.closeWarningFor(ctx, Source.SPEED_CAMERA))

        master.isChecked = false
        assertFalse(Prefs.closeWarning(ctx))
        assertTrue("greyed out while the warning is off", rows.none { it.isEnabled })
        // Their own choices are kept for when it's back on.
        assertEquals(setOf(Source.RED_LIGHT_CAMERA, Source.WAZE_POLICE, Source.SCHOOL_ZONE), Prefs.closeWarningSources(ctx))
        master.isChecked = true
        assertTrue(rows.all { it.isEnabled })
        activity.finish()
    }
}
