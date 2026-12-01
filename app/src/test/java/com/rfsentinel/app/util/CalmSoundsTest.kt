package com.rfsentinel.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CalmSoundsTest {
    @Test
    fun everyCalmStyleIsSoftAndClickFree() {
        for (style in 1 until Beeper.STYLE_NONE) {
            val pcm = Beeper.calmPcm(style)
            assertTrue("style $style is empty", pcm.isNotEmpty())
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("style $style peak $peak", peak in 5_000..(0.61 * Short.MAX_VALUE).toInt())
            assertTrue("style $style starts with a click", abs(pcm.first().toInt()) < 500)
            assertTrue("style $style ends with a click", abs(pcm.last().toInt()) < 500)
            val twice = Beeper.calmPcm(style, following = true)
            assertTrue(twice.size > pcm.size * 2)
        }
    }

    @Test
    fun classicAndNoneHaveNoCalmNotes() {
        assertEquals(0, Beeper.calmPcm(Beeper.STYLE_CLASSIC).size)
        assertEquals(0, Beeper.calmPcm(Beeper.STYLE_NONE).size)
        assertEquals(Beeper.STYLE_COUNT, Beeper.STYLE_NAMES.size)
    }
}
