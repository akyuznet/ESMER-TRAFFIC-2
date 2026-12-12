package com.rfsentinel.app.util

import com.rfsentinel.app.detect.Category
import com.rfsentinel.app.detect.Hit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateAndSpokenTest {

    @Test
    fun versionsCompareNumerically() {
        assertTrue(UpdateChecker.isNewer("2.11.1", "2.11.0"))
        assertTrue(UpdateChecker.isNewer("v2.12.0", "2.11.9"))
        assertTrue(UpdateChecker.isNewer("2.11.10", "2.11.9")) // not a string comparison
        assertFalse(UpdateChecker.isNewer("2.11.0", "2.11.0"))
        assertFalse(UpdateChecker.isNewer("2.10.6", "2.11.0"))
        assertTrue(UpdateChecker.isNewer("3.0", "2.11.0"))
    }

    private fun hit(c: Category, label: String) = Hit(c, label, 80, "", "")

    @Test
    fun shortWordsAreShort() {
        assertEquals("Plate camera", Spoken.shortWord(hit(Category.ALPR, "Known plate camera ahead")))
        assertEquals("Police aircraft", Spoken.shortWord(hit(Category.AIRCRAFT, "Police helicopter")))
        assertEquals("Aircraft circling", Spoken.shortWord(hit(Category.AIRCRAFT, "Aircraft circling low")))
        Category.entries.forEach { c -> assertTrue(Spoken.shortWord(hit(c, "x")).split(' ').size <= 2) }
    }

    @Test
    fun distancesAreSaidInFeetAndMilesToo() {
        assertEquals("100 feet", Spoken.distanceWords(10.0, feet = true))
        assertEquals("500 feet", Spoken.distanceWords(150.0, feet = true))
        assertEquals("0.2 miles", Spoken.distanceWords(300.0, feet = true))
        assertEquals("1 mile", Spoken.distanceWords(1609.0, feet = true))
        assertEquals("1.2 miles", Spoken.distanceWords(1931.0, feet = true))
        assertEquals("2 miles", Spoken.distanceWords(3219.0, feet = true))
    }
}
