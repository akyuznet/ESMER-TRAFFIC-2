package com.rfsentinel.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The map's speed limit sign: a limit found here drawn as before, the last known one (held) faded. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class SpeedGaugeHeldTest {

    private fun gauge(held: Boolean, miles: Boolean = false) = SpeedGaugeView(ApplicationProvider.getApplicationContext()).apply {
        set(50f, 60, miles = miles, dark = false, limitHeld = held)
        measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun draw(v: View): Bitmap =
        Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    /** A point on the sign's white face, above the number (the card is [u] high; the sign [u] x 0.92 beside it). */
    private fun faceOf(b: Bitmap): Int {
        val u = b.height - 1f
        val sign = u * 0.92f
        val cx = u * 1.12f + sign / 2
        return b.getPixel(cx.toInt(), (u / 2 - sign * 0.30f).toInt())
    }

    /** A point inside the speed card, left of the number. */
    private fun cardOf(b: Bitmap): Int { val u = b.height - 1f; return b.getPixel((u * 0.1f).toInt(), (u * 0.5f).toInt()) }

    @Test
    fun aFreshLimitIsOpaqueAHeldOneFaded() {
        val fresh = draw(gauge(held = false))
        val held = draw(gauge(held = true))
        assertEquals("fresh sign: solid white", 255, Color.alpha(faceOf(fresh)))
        assertEquals(255, Color.red(faceOf(fresh)))
        val a = Color.alpha(faceOf(held))
        assertTrue("held sign: about ${SpeedGaugeView.HELD_ALPHA}/255 opaque, was $a", a in SpeedGaugeView.HELD_ALPHA - 3..SpeedGaugeView.HELD_ALPHA + 3)
        assertEquals("the speed card is not faded", Color.alpha(cardOf(fresh)), Color.alpha(cardOf(held)))
        assertEquals("same size either way", fresh.width, held.width)
    }

    @Test
    fun theMilesPlateFadesToo() {
        val a = Color.alpha(faceOf(draw(gauge(held = true, miles = true))))
        assertTrue("held plate: about ${SpeedGaugeView.HELD_ALPHA}/255 opaque, was $a", a in SpeedGaugeView.HELD_ALPHA - 3..SpeedGaugeView.HELD_ALPHA + 3)
        assertEquals(255, Color.alpha(faceOf(draw(gauge(held = false, miles = true)))))
    }

    @Test
    fun theFlagAndTheDescriptionFollowTheLimit() {
        val g = gauge(held = true)
        assertTrue(g.held)
        assertEquals("Speed 50 kilometres per hour, last known limit 60", g.contentDescription)
        g.set(50f, 60, miles = false, dark = false, limitHeld = false)
        assertFalse("a new limit found: not faded", g.held)
        assertEquals("Speed 50 kilometres per hour, limit 60", g.contentDescription)
        g.set(50f, null, miles = false, dark = false, limitHeld = true)
        assertFalse("no limit, nothing to fade", g.held)
    }
}
