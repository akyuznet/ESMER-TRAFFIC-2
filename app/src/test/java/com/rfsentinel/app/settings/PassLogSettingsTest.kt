package com.rfsentinel.app.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.AppCompatSpinner
import com.google.android.material.switchmaterial.SwitchMaterial
import com.rfsentinel.app.R
import com.rfsentinel.app.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Settings › Passed alerts log, and the main menu: the log in, History out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PassLogSettingsTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(root)
        return out
    }

    @Test
    fun aSectionWithTheSwitchOffAndTwoWeeksAboveData() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val views = allViews(activity.window.decorView)
        val texts = views.filterIsInstance<TextView>().map { it.text.toString() }
        val header = texts.indexOfFirst { it.endsWith("Passed alerts log") }
        val data = texts.indexOfFirst { it.endsWith("  Data") }
        assertTrue("its header: $header, Data's: $data", header >= 0 && data > header)
        assertFalse("no match history settings left", texts.any { it.contains("match history", ignoreCase = true) || it == "Keep history for" || it == "List size" })

        val sw = views.filterIsInstance<SwitchMaterial>().single { it.text == "Log passed alerts" }
        assertFalse("off by default", sw.isChecked)
        val keep = views.filterIsInstance<AppCompatSpinner>().single { it.contentDescription == "Keep records for" }
        assertEquals("2 weeks", keep.selectedItem)

        sw.isChecked = true
        assertTrue(Prefs.passLog(ctx))
        keep.setSelection(Prefs.PASS_LOG_KEEP_CHOICES.indexOf(30))
        keep.onItemSelectedListener!!.onItemSelected(keep, null, keep.selectedItemPosition, 0)
        assertEquals(30, Prefs.passLogKeepDays(ctx))
        activity.finish()
    }

    @Test
    fun theMenuHasThePassedAlertsLogAndNoHistory() {
        val menu = android.widget.PopupMenu(ctx, View(ctx)).menu
        android.view.MenuInflater(ctx).inflate(R.menu.menu_main, menu)
        val item = menu.findItem(R.id.action_pass_log)
        assertNotNull(item)
        assertEquals("Passed alerts log", item.title.toString())
        val titles = buildList {
            fun walk(m: android.view.Menu) { for (i in 0 until m.size()) { add(m.getItem(i).title.toString()); m.getItem(i).subMenu?.let { walk(it) } } }
            walk(menu)
        }
        assertFalse(titles.toString(), titles.any { it.contains("history", ignoreCase = true) })
    }
}
