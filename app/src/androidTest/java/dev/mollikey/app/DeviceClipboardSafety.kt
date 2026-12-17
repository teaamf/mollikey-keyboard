package dev.mollikey.app

import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.data.Repository
import org.junit.Assume
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** This fixture intentionally reads/writes the device clipboard, including enabling its watcher. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class UsesDeviceClipboard

/**
 * Runs on a personal phone must not touch its global clipboard. Apply before @Before or
 * the test body: disabling incidental chips alone cannot protect against a test
 * that explicitly enables them again. App-data backups do not contain this data.
 */
class DeviceClipboardSafety(
    private val preserve: () -> Boolean = {
        InstrumentationRegistry.getArguments().getString("preserveDeviceClipboard") == "true"
    },
    private val disableIncidentalClipboard: () -> Unit = {
        Repository.get(InstrumentationRegistry.getInstrumentation().targetContext).clipboardChips = false
    },
) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            if (preserve()) {
                Assume.assumeTrue("Requires a disposable device clipboard", description.getAnnotation(UsesDeviceClipboard::class.java) == null)
                disableIncidentalClipboard()
            }
            base.evaluate()
        }
    }
}
