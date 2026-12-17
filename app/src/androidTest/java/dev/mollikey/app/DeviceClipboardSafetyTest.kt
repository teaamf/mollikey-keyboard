package dev.mollikey.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/** Control-flow fixtures only: no real clipboard or app preference is read or written. */
@RunWith(AndroidJUnit4::class)
class DeviceClipboardSafetyTest {
    private fun statement(action: () -> Unit) = object : Statement() {
        override fun evaluate() = action()
    }

    @Test fun protectedClipboardFixtureIsSkippedBeforeSetupOrBody() {
        var prepared = false
        var ran = false
        val rule = DeviceClipboardSafety(preserve = { true }, disableIncidentalClipboard = { prepared = true })
        val description = Description.createTestDescription(javaClass, "fixture", UsesDeviceClipboard())
        try {
            rule.apply(statement { ran = true }, description).evaluate()
            fail("The marked fixture must be skipped")
        } catch (_: AssumptionViolatedException) { }
        assertFalse("even fixture setup must not run", prepared)
        assertFalse("clipboard fixture body must not run", ran)
    }

    @Test fun protectedOrdinaryFixtureDisablesIncidentalReadsBeforeRunning() {
        var prepared = false
        var ran = false
        val rule = DeviceClipboardSafety(preserve = { true }, disableIncidentalClipboard = { prepared = true })
        rule.apply(statement { assertTrue(prepared); ran = true },
            Description.createTestDescription(javaClass, "ordinary")).evaluate()
        assertTrue(ran)
    }

    @Test fun disposableDeviceStillRunsTheFullClipboardFixture() {
        var prepared = false
        var ran = false
        val rule = DeviceClipboardSafety(preserve = { false }, disableIncidentalClipboard = { prepared = true })
        rule.apply(statement { ran = true },
            Description.createTestDescription(javaClass, "fixture", UsesDeviceClipboard())).evaluate()
        assertTrue(ran)
        assertFalse("no personal-device preference override on the disposable run", prepared)
    }
}
