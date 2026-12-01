package com.rfsentinel.app.ui

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class CenterAlertTest {
    @Test
    fun darkColoursGetWhiteTextAndYellowGetsBlack() {
        assertEquals(Color.WHITE, CenterAlert.inkOn(CENTER_ALERT_COLORS.first { it.first == "Red" }.second))
        assertEquals(Color.WHITE, CenterAlert.inkOn(CENTER_ALERT_COLORS.first { it.first == "Blue" }.second))
        assertEquals(Color.BLACK, CenterAlert.inkOn(CENTER_ALERT_COLORS.first { it.first == "Yellow" }.second))
    }

    @Test
    fun eachKindStartsWithAColourFromTheList() {
        val palette = CENTER_ALERT_COLORS.map { it.second }
        CenterAlert.Kind.entries.forEach { assertTrue(it.name, it.defaultColor in palette) }
        // Cameras, police, other Waze reports, over-speed and school zones each look different.
        val five = listOf(CenterAlert.Kind.CAMERA, CenterAlert.Kind.POLICE, CenterAlert.Kind.WAZE, CenterAlert.Kind.OVERSPEED, CenterAlert.Kind.SCHOOL)
        assertEquals(5, five.map { it.defaultColor }.toSet().size)
    }
}
