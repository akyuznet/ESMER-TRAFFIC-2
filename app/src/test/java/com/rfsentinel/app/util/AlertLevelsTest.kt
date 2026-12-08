package com.rfsentinel.app.util

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.rfsentinel.app.detect.Tier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings › Alerts › Normal / Critical alerts volume. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AlertLevelsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun bothStartAtFullSoAlertsSoundAsBefore() {
        assertEquals(100, Prefs.alertLevelNormal(ctx))
        assertEquals(100, Prefs.alertLevelCritical(ctx))
        assertEquals(1f, Prefs.alertGain(ctx, critical = false), 0f)
        assertEquals(1f, Prefs.alertGain(ctx, critical = true), 0f)
    }

    @Test
    fun theTwoAreSeparateAndStayBetween10And100() {
        Prefs.setAlertLevelNormal(ctx, 40)
        Prefs.setAlertLevelCritical(ctx, 90)
        assertEquals(0.4f, Prefs.alertGain(ctx, critical = false), 0.001f)
        assertEquals(0.9f, Prefs.alertGain(ctx, critical = true), 0.001f)
        Prefs.setAlertLevelNormal(ctx, 0)
        Prefs.setAlertLevelCritical(ctx, 150)
        assertEquals(Prefs.MIN_ALERT_LEVEL, Prefs.alertLevelNormal(ctx))
        assertEquals(100, Prefs.alertLevelCritical(ctx))
    }

    @Test
    fun strongAndFollowingAlertsAreCriticalTheRestNormal() {
        assertTrue(AlertPlayer.isCritical(Tier.STRONG, following = false))
        assertTrue(AlertPlayer.isCritical(Tier.WEAK, following = true))
        assertTrue(AlertPlayer.isCritical(Tier.MEDIUM, following = true))
        assertFalse(AlertPlayer.isCritical(Tier.MEDIUM, following = false))
        assertFalse(AlertPlayer.isCritical(Tier.WEAK, following = false))
    }
}
