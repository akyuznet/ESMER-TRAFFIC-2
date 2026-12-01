package com.rfsentinel.app.util

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DefaultSettingsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun aFreshInstallStartsWithTheOwnersSetUp() {
        DefaultSettings.apply(ctx)
        assertEquals(3, Prefs.alertSoundStyle(ctx))
        assertEquals(1, Prefs.overSpeedDeltaKmh(ctx))
        assertEquals(35, Prefs.overSpeedMinKmh(ctx))
        assertEquals(0.85f, Prefs.voicePitch(ctx), 0.001f)
        assertTrue(Prefs.voiceEnabled(ctx))
        // Still asks for permissions on first start.
        assertFalse(Prefs.onboardingDone(ctx))
    }

    @Test
    fun anExistingChoiceIsKept() {
        Prefs.setAlertSoundStyle(ctx, 1)
        DefaultSettings.apply(ctx)
        assertEquals(1, Prefs.alertSoundStyle(ctx))
    }
}
