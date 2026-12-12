package com.rfsentinel.app.util

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Each piece of hardware's own log, in its own file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HwLogTest {
    private val ctx: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun eachLogKeepsItsOwnFile() {
        HwLog.init(ctx)
        val a = HwLog("A", "test-a.log")
        val b = HwLog("B", "test-b.log")
        assertTrue(a.isEmpty(ctx))
        a.log("only in A")
        assertFalse(a.isEmpty(ctx))
        assertTrue(b.isEmpty(ctx))
        val report = a.report(ctx, "A · live", "USB devices plugged in now:\n  none\n")
        assertTrue(report, "ESMER TRAFFIC - A log" in report && "Status: A · live" in report && "only in A" in report && "none" in report)
        assertFalse("only in A" in b.report(ctx, ""))
        assertEquals(HwLogs.all.size, HwLogs.all.map { it.file }.toSet().size)
    }
}
