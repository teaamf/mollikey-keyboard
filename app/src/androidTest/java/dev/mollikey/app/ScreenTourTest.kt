package dev.mollikey.app

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * D52: the rendered check the UI protocol asks for. Walks the main screens and saves a screenshot of each to the app's
 * files ("tour/NN-name.png"), to be looked at. It asserts only that each screen was reached; judging is for people.
 */
@RunWith(AndroidJUnit4::class)
class ScreenTourTest {
    @get:org.junit.Rule val clipboardSafety = DeviceClipboardSafety()
    @get:Rule val compose = createEmptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val dir = File(inst.targetContext.filesDir, "tour").apply { deleteRecursively(); mkdirs() }
    private var main: ActivityScenario<MainActivity>? = null
    private var n = 0

    @After fun close() { main?.close() }

    private fun waitFor(what: String, ms: Long = 20000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) { if (runCatching(cond).getOrDefault(false)) return; SystemClock.sleep(150); runCatching { compose.mainClock.advanceTimeBy(150) } }
        throw AssertionError("Timed out waiting for $what")
    }
    private fun exists(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun see(text: String, ms: Long = 20000) = waitFor("'$text'", ms) { exists(hasText(text, substring = true)) }
    private fun tap(m: SemanticsMatcher, what: String) {
        waitFor(what) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(m).onFirst().also { runCatching { it.performScrollTo() } }.performClick(); compose.waitForIdle()
    }
    private fun tapText(t: String) = tap(hasText(t) and hasClickAction() or (hasClickAction() and hasAnyDescendant(hasText(t))), "'$t'")
    private fun tapDesc(d: String) = tap(hasContentDescription(d, substring = true) and hasClickAction(), "[$d]")
    private fun fitsOnOneLine(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(text), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("'$text' stays whole and readable", layouts.size == 1 && layouts.single().lineCount == 1 &&
            !layouts.single().isLineEllipsized(0))
    }
    private fun shot(name: String) {
        compose.waitForIdle(); SystemClock.sleep(600)
        waitFor("MolliKey in front before $name", 5000) {
            inst.uiAutomation.rootInActiveWindow?.packageName?.toString() == inst.targetContext.packageName
        }
        val b: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        File(dir, "%02d-%s.png".format(++n, name)).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun tour() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", ms = 90000)
        waitFor("effective chosen keyboard", 30000) {
            exists(hasText("You type with")) || exists(hasText("Chosen keyboard"))
        }
        compose.onNode(hasText("Import"), useUnmergedTree = true).performScrollTo()
        fitsOnOneLine("Import"); shot("home")
        tapDesc("Built-in examples"); shot("home-builtin")
        tapText("English"); see("Groups"); shot("keyboard")
        tapText("Latin letters"); shot("group")
        if (!exists(hasText("n")) && exists(hasContentDescription("Next columns", substring = true) and hasClickAction())) {
            tapDesc("Next columns")
            fitsOnOneLine("n")
            tapDesc("Previous columns")
        } else {
            fitsOnOneLine("n")
        }
        tapDesc("q, row 1"); fitsOnOneLine("w"); shot("group-selected")
        tapDesc("Back to"); tapDesc("Back to")
        tapText("New keyboard"); shot("new-keyboard")
        tapDesc("Back to")
        tapText("Phone services"); see("Completion"); shot("phone-services")
        tapDesc("Back to"); tapText("Settings"); shot("settings-keys")
        compose.onNode(hasText("Key sound")).performScrollTo()
        listOf("Light", "Medium", "Strong").forEach(::fitsOnOneLine); shot("settings-feedback")
        tapText("Library"); see("Keys"); shot("library")
        tapText("Keys"); shot("keys")
        tapText("New key"); shot("new-key")
        tapDesc("Change"); shot("new-key-actions")
    }
}
