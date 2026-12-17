package dev.mollikey.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityViewCheckResult
import com.google.android.apps.common.testing.accessibility.framework.checks.TouchTargetSizeCheck
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import org.hamcrest.Description
import org.hamcrest.TypeSafeMatcher
import androidx.core.view.ViewCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.data.Repository
import dev.mollikey.app.ime.KeyboardView
import dev.mollikey.app.ime.MolliKeyImeService
import dev.mollikey.app.ui.MainActivity
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.CheckResult
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Visual editor v1 certification (D41): a keyboard built from nothing through the UI only, the way a user does it.
 * Every object is made with the editor's own controls: no service call, no JSON. The only stand-in is the system's file
 * picker, answered with real files (Espresso-Intents), because its UI belongs to another app. Then the keyboard is used
 * in a real host field through the real IME, exported to a .mollikey file, the authored data is reset and the owned
 * files wiped, the file is imported, and the same behaviour is checked again.
 */
@RunWith(AndroidJUnit4::class)
class VisualAuthoringCertificationTest {
    @get:org.junit.Rule val clipboardSafety = DeviceClipboardSafety()
    @get:Rule val compose = createEmptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val ui = inst.uiAutomation
    private val repo get() = Repository.get(ctx)
    private val ime = "${ctx.packageName}/.ime.MolliKeyImeService"
    private val traceVariantHistory = InstrumentationRegistry.getArguments().getString("traceVariantHistory") == "true"
    private var main: ActivityScenario<MainActivity>? = null
    private var host: ActivityScenario<TestHostActivity>? = null

    /** Run a shell command and wait for it to finish (closing the stream without reading lets the next command race it). */
    private fun shell(cmd: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    @Before fun setUp() {
        // Start with no keyboard chosen: a choice left by an earlier run (on a device where the app isn't reinstalled
        // between runs) would otherwise already point at this test's keyboard, which has the same id each time.
        repo.selectedKeyboardId = null
        // Re-bind the IME so it runs in this instrumented process; each step completes before the next ("ime set" for an
        // IME that isn't enabled yet fails with "unrecognized IME ID", and the host field then has no MolliKey).
        // Android registers a freshly installed keyboard a moment after the install: until it lists ours, enabling it
        // fails ("Unknown input method") and every test would run without MolliKey. Wait for it, then require success.
        val listed = SystemClock.uptimeMillis() + 30000
        while (ime.substringAfter('/').let { svc -> shell("ime list -a -s").lines().none { it.trim() == ime || it.trim().endsWith(svc) } } &&
            SystemClock.uptimeMillis() < listed) SystemClock.sleep(250)
        variantHistoryEvent("before-test-ime-rebind")
        shell("ime disable $ime")
        variantHistoryEvent("after-test-ime-disable")
        shell("ime enable $ime").let { check(!it.contains("Unknown")) { "MolliKey's keyboard isn't registered: $it" } }
        shell("ime set $ime").let { check(!it.contains("Unknown")) { "MolliKey can't be selected: $it" } }
        val selectionDeadline = SystemClock.uptimeMillis() + 20_000
        while (shell("settings get secure default_input_method").trim() != ime && SystemClock.uptimeMillis() < selectionDeadline) {
            shell("ime enable $ime")
            shell("ime set $ime")
            SystemClock.sleep(250)
        }
        check(shell("settings get secure default_input_method").trim() == ime) { "Android did not select MolliKey" }
        variantHistoryEvent("after-test-ime-set")
        shell("settings put secure show_ime_with_hard_keyboard 1")
        compose.enableAccessibilityChecks(AccessibilityValidator().setRunChecksFromRootView(true).setSuppressingResultMatcher(keyboardShapedKey))
        Intents.init()
    }

    private val keyboardShapedKey = object : TypeSafeMatcher<AccessibilityViewCheckResult>() {
        override fun describeTo(d: Description) { d.appendText("a keyboard-shaped target: 48 dp tall, at least 24 dp wide") }
        override fun matchesSafely(r: AccessibilityViewCheckResult): Boolean {
            if (r.accessibilityHierarchyCheck != TouchTargetSizeCheck::class.java) return false
            val b = r.element?.boundsInScreen ?: return false
            val density = ctx.resources.displayMetrics.density
            return b.height / density >= 47.5f && b.width / density >= 24
        }
    }
    @After fun tearDown() { Intents.release(); main?.close(); host?.close() }

    // --- UI helpers: everything a user taps or types --------------------------------------------------------------

    private fun waitFor(what: String, timeoutMs: Long = 20000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (runCatching(cond).getOrDefault(false)) return; SystemClock.sleep(150)
            // Let the app's own timers run (auto-save waits 700 ms): the test clock moves only when told to.
            runCatching { compose.mainClock.advanceTimeBy(150) } }
        val screen = runCatching<String> { compose.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes().take(60)
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString() }.joinToString(" | ") }.getOrNull()
        throw AssertionError("Timed out waiting for $what. Screen: $screen")
    }
    private fun exists(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun node(m: SemanticsMatcher, what: String): SemanticsNodeInteraction {
        // Lazy rows compose only what is visible: scroll each scrollable container to the target first.
        if (!exists(m)) compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().indices.forEach { i ->
            runCatching { compose.onAllNodes(hasScrollToNodeAction())[i].performScrollToNode(m) } }
        waitFor(what) { exists(m) }
        return compose.onAllNodes(m, useUnmergedTree = true).onLast()
    }
    /** Click the clickable thing showing [text] (inside the open dialog if there is one). */
    private fun step(what: String) = android.util.Log.i("MolliKeyCert", what)
    private fun click(text: String, inDialog: Boolean = false) {
        step("click '$text'${if (inDialog) " (dialog)" else ""}")
        val m = hasText(text) and (if (inDialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog()))
        val target = node(m, "'$text'")
        runCatching { target.performScrollTo() }
        // The text node itself, or the clickable that contains it.
        if (exists(m and hasClickAction())) target.performClick()
        else compose.onAllNodes(hasClickAction() and hasAnyDescendant(hasText(text)) and (if (inDialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog())), useUnmergedTree = true).onLast().also { runCatching { it.performScrollTo() } }.performClick()
        compose.waitForIdle()
    }
    /** A dropdown menu item (menus are their own popup window; the item is the clickable row showing [text]). */
    private fun clickMenuItem(text: String) {
        step("menu '$text'")
        val m = hasClickAction() and (hasText(text) or hasAnyDescendant(hasText(text)))
        waitFor("menu item '$text'") { compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val target = compose.onAllNodes(m, useUnmergedTree = true).onLast()
        runCatching { target.performScrollTo() }
        target.assertIsDisplayed().performClick(); compose.waitForIdle()
    }
    /** Type into the text field labelled [label] (in the open dialog if there is one). */
    private fun type(label: String, text: String, inDialog: Boolean = true) {
        val m = hasSetTextAction() and hasText(label, substring = true) and (if (inDialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog()))
        waitFor("field '$label'") { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(m).onLast().also { runCatching { it.performScrollTo() } }.performTextReplacement(text)
        compose.waitForIdle()
    }
    /** A control shown as a symbol, found by its spoken name. */
    private fun seeDesc(desc: String, timeoutMs: Long = 20000) = waitFor("[$desc] on screen", timeoutMs) { exists(hasContentDescription(desc, substring = true)) }
    private fun see(text: String, substring: Boolean = true, timeoutMs: Long = 20000) = step("see '$text'").let { waitFor("'$text' on screen", timeoutMs) { exists(hasText(text, substring = substring)) } }
    private fun applied() { waitFor("the change to be saved") { exists(hasText("Saved to draft", substring = true)) || exists(hasText("Created", substring = true)) || exists(hasText("saved", substring = true)) } }

    /** Answer the next system file picker with [file] (a real file; the picker's own UI belongs to another app). */
    private fun pickerReturns(file: File, action: String) {
        Intents.intending(hasAction(action)).respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))))
    }

    /** Tap the key showing [label] in the editor's keyboard preview (a real touch on the preview view). */
    private fun tapPreviewKey(label: String) {
        var at: Pair<Float, Float>? = null
        waitFor("preview key '$label'") {
            var found: Pair<Float, Float>? = null
            main!!.onActivity { a -> previews(a.window.decorView).forEach { v -> TestHooks.keyCenterOnScreen(v, label)?.let { found = it } } }
            at = found; found != null
        }
        injectTap(at!!.first, at!!.second)
        compose.waitForIdle()
    }
    private fun previews(v: View): List<KeyboardView> = when (v) {
        is KeyboardView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { previews(v.getChildAt(it)) }
        else -> emptyList()
    }
    private fun inject(action: Int, x: Float, y: Float, down: Long, sync: Boolean = true) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        assertTrue(ui.injectInputEvent(e, sync)); e.recycle()
    }
    private fun injectTap(x: Float, y: Float, holdMs: Long = 40) {
        val t = SystemClock.uptimeMillis(); inject(MotionEvent.ACTION_DOWN, x, y, t, sync = holdMs >= 200)
        try { SystemClock.sleep(holdMs) } finally { inject(MotionEvent.ACTION_UP, x, y, t, sync = true) }
    }

    // --- The real IME in a real host field -------------------------------------------------------------------------

    private fun imeKey(label: String): Pair<Float, Float> {
        var c: Pair<Float, Float>? = null
        waitFor("IME key '$label'", 10000) { c = TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, label) }; c != null }
        return c!!
    }
    private fun pressKey(label: String, holdMs: Long = 40) {
        val n = touches(); val (x, y) = imeKey(label); injectTap(x, y, holdMs)
        waitFor("touch on '$label' handled", 5000) { touches() > n }
        TestHooks.ime()?.currentInputConnection?.getTextBeforeCursor(1, 0); inst.waitForIdleSync()
    }
    private fun touches(): Int { var n = 0; inst.runOnMainSync { n = (TestHooks.ime()?.let(TestHooks::keyboardView)?.let(TestHooks::touchesFinished)) ?: 0 }; return n }
    private fun hostText(): String { var t = ""; host!!.onActivity { t = it.editor.text.toString() }; return t }

    @Test fun aBrokenDraftDoesNotClaimToBeOnTheKeyboard() {
        val previous = publishStatusFixture("old")
        val fixture = statusFixture("new")
        val dangling = Codec.encode(fixture.copy(buttons = fixture.buttons.filterNot { it.id == "status-fixture-key" }))
        val rawDraft = File(ctx.filesDir, "mollikey/workspace.json")
        val falseSuccess = mutableListOf<String>()
        for ((kind, broken) in listOf("unreadable" to "{ not json", "invalid" to dangling)) {
            rawDraft.writeText(broken)
            ActivityScenario.launch(MainActivity::class.java).use {
                see("Your draft can't be edited as it is")
                assertEquals(previous, repo.config.active())
                if (exists(hasContentDescription("On the keyboard"))) falseSuccess += kind
            }
            typeStatusFixture("old")
            assertEquals(previous, repo.config.active())
            assertEquals(broken, rawDraft.readText())
        }
        assertTrue("The editor claimed the broken draft was on the keyboard: $falseSuccess", falseSuccess.isEmpty())
    }

    @Test fun anUnreadableSavedDraftOffersRetryAndKeepsTheOldKeyboard() {
        val config = repo.config
        val previous = publishStatusFixture("old")
        val pending = Codec.encode(statusFixture("new"))
        assertTrue(config.saveDraftJson(pending) is CheckResult.Checked)
        val draft = File(ctx.filesDir, "mollikey/workspace.json")
        val retained = File(draft.parentFile, "workspace.fixture-preserved")
        assertTrue(draft.renameTo(retained))
        try {
            assertTrue(draft.mkdir())
            main = ActivityScenario.launch(MainActivity::class.java)
            see("Could not read the saved draft. Check storage and try again.", substring = false)
            see("Try loading again")
            assertFalse(exists(hasContentDescription("On the keyboard")))
            see("Start from the built-in keyboards")
            see("Start from the keyboards in use")
            captureEditorStatus("storage-draft-unreadable")
            assertEquals(previous, config.active())
            typeStatusFixture("old")
            main?.close()
            main = ActivityScenario.launch(MainActivity::class.java)
            see("Try loading again")
            assertEquals(pending, retained.readText())
            assertTrue(draft.delete())
            assertTrue(retained.renameTo(draft))
            click("Try loading again")
            see("Your keyboards")
            seeDesc("On the keyboard")
            assertEquals(pending, config.draftJson())
            assertFalse(previous.generation == config.active().generation)
            typeStatusFixture("new")
        } finally {
            if (retained.exists()) {
                if (draft.isDirectory) check(draft.delete())
                check(retained.renameTo(draft))
            }
        }
    }

    @Test fun anUnreadableActivePointerExplainsWhyTheLastKeyboardStillTypes() {
        val config = repo.config
        val previous = publishStatusFixture("old")
        val pointer = File(ctx.filesDir, "mollikey/ACTIVE")
        val retained = File(pointer.parentFile, "ACTIVE.fixture-preserved")
        assertTrue(pointer.renameTo(retained))
        try {
            assertTrue(pointer.mkdir())
            main = ActivityScenario.launch(MainActivity::class.java)
            val warning = "Could not read the active configuration. MolliKey is using a previously verified configuration."
            see(warning, substring = false)
            captureEditorStatus("storage-active-unreadable")
            assertTrue(pointer.delete())
            assertTrue(retained.renameTo(pointer))
            click("Check active configuration again")
            waitFor("the pointer warning to clear") { !exists(hasText(warning)) }
            assertTrue(pointer.renameTo(retained))
            assertTrue(pointer.mkdir())
            assertEquals(previous.generation, config.active().generation)
            typeStatusFixture("old")
            assertEquals(previous.generation.toString(), retained.readText())
        } finally {
            if (retained.exists()) {
                if (pointer.isDirectory) check(pointer.delete())
                check(retained.renameTo(pointer))
            }
        }
        assertEquals(previous, config.active())
    }

    @Test fun confirmedRecoveryPreservesUnreadableBytesAndKeepsTyping() {
        val config = repo.config
        val previous = publishStatusFixture("old")
        val draft = File(ctx.filesDir, "mollikey/workspace.json")
        val beforeArchives = draft.parentFile!!.listFiles().orEmpty()
            .filter { it.name.startsWith("recovered-draft-") }.map { it.name }.toSet()
        val bad = byteArrayOf(-1, 24, -52)
        draft.writeBytes(bad)
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Could not read the saved draft. Check storage and try again.", substring = false)
        click("Start from the keyboards in use")
        see("MolliKey keeps the unreadable original in its internal storage.")
        click("Replace the draft", inDialog = true)
        see("Your keyboards")
        seeDesc("On the keyboard")
        val archive = draft.parentFile!!.listFiles().orEmpty()
            .filter { it.name.startsWith("recovered-draft-") && it.name !in beforeArchives }.single()
        org.junit.Assert.assertArrayEquals(bad, File(archive, "workspace.json").readBytes())
        assertEquals(previous, config.active())
        typeStatusFixture("old")
    }

    @Test fun aFailedDraftRecoveryKeepsTheRepairScreenAndPriorKeyboard() {
        val previous = publishStatusFixture("old")
        val rawDraft = File(ctx.filesDir, "mollikey/workspace.json")
        val broken = "{ not json"
        rawDraft.writeText(broken)
        val blocker = File(rawDraft.parentFile, ".workspace.json.tmp")
        assertTrue("Could not install the isolated fixture write blocker", blocker.mkdir())
        try {
            main = ActivityScenario.launch(MainActivity::class.java)
            see("Your draft can't be edited as it is")
            seeDesc("Fix the draft to update the keyboard")
            click("Start from the built-in keyboards")
            click("Replace the draft", inDialog = true)
            see("Could not save the replacement draft. Try again.", substring = false)
            assertFalse(exists(hasText(".workspace.json.tmp", substring = true)))
            see("Your draft can't be edited as it is")
            captureEditorStatus("repair")
            assertFalse(exists(hasText("A fresh draft is ready.")))
            assertEquals(broken, rawDraft.readText())
            assertEquals(previous, repo.config.active())
            typeStatusFixture("old")
            assertTrue(blocker.delete())
            main?.close()
            main = ActivityScenario.launch(MainActivity::class.java)
            see("Your draft can't be edited as it is")
            click("Start from the keyboards in use")
            click("Replace the draft", inDialog = true)
            see("Your keyboards")
            seeDesc("On the keyboard")
            assertEquals(previous, repo.config.active())
            typeStatusFixture("old")
        } finally {
            if (blocker.isDirectory) blocker.delete()
        }
    }

    @Test fun recoveryFromBuiltInsAppliesTheNewDraft() {
        val previous = publishStatusFixture("old")
        File(ctx.filesDir, "mollikey/workspace.json").writeText("{ not json")
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your draft can't be edited as it is")
        click("Start from the built-in keyboards")
        click("Replace the draft", inDialog = true)
        see("Your keyboards")
        val recovered = requireNotNull(repo.config.draft().bundle)
        assertFalse("The recovered draft differs from the previous keyboard", previous.bundle == recovered)
        assertFalse("The mark cannot report a draft the keyboard has not loaded",
            exists(hasContentDescription("On the keyboard")) && repo.config.active().bundle != recovered)
        waitFor("the built-in draft to reach the active keyboard") { repo.config.active().bundle == recovered }
        seeDesc("On the keyboard")
        assertFalse(recovered.keyboards.any { it.id == "status-fixture" })
        typeStatusFixture("a", keyboard = "english", label = "a")
    }

    @Test fun recoveryFromTheKeyboardInUseDoesNotPublishAgain() {
        val previous = publishStatusFixture("old")
        val exactSource = repo.config.draftJson()
        File(ctx.filesDir, "mollikey/workspace.json").writeText("{ not json")
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your draft can't be edited as it is")
        click("Start from the keyboards in use")
        click("Replace the draft", inDialog = true)
        see("Your keyboards")
        seeDesc("On the keyboard")
        assertEquals(exactSource, repo.config.draftJson())
        assertEquals(previous, repo.config.active())
        main!!.recreate()
        seeDesc("On the keyboard")
        assertEquals(previous, repo.config.active())
        typeStatusFixture("old")
    }

    @Test fun activationFailureSurvivesRecreationAndRetryReachesTheHost() {
        val config = repo.config
        val previous = publishStatusFixture("old")
        val pending = Codec.encode(statusFixture("new"))
        val blocker = File(ctx.filesDir, "mollikey/.ACTIVE.tmp")
        assertTrue("Could not install the isolated fixture write blocker", blocker.mkdir())
        try {
            assertTrue(config.saveDraftJson(pending) is CheckResult.Checked)
            typeStatusFixture("old")
            main = ActivityScenario.launch(MainActivity::class.java)
            val warning = "Saved; the keyboard still has the previous version. Try again"
            seeDesc(warning)
            see("Your changes are saved. The keyboard still uses the previous version. Try again.", substring = false)
            assertFalse(exists(hasText(".ACTIVE.tmp", substring = true)))
            assertEquals(previous, config.active())
            assertEquals(pending, config.draftJson())
            assertTrue("Could not lift the isolated fixture write blocker", blocker.delete())
            main!!.recreate()
            seeDesc(warning)
            compose.onNode(hasContentDescription(warning) and hasClickAction()).assert(
                SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.LiveRegion,
                    androidx.compose.ui.semantics.LiveRegionMode.Polite),
            )
            captureEditorStatus("behind")
            assertEquals(previous, config.active())
            clickDesc(warning)
            waitFor("the saved draft to reach the active keyboard") { config.active().bundle == config.draft().bundle }
            seeDesc("On the keyboard")
            captureEditorStatus("on")
            assertFalse("The old generation cannot satisfy the retry", previous.generation == config.active().generation)
            assertEquals(pending, config.draftJson())
            typeStatusFixture("new")
        } finally {
            if (blocker.isDirectory) blocker.delete()
        }
    }

    private fun fragmentFixture(): Workspace = statusFixture("base").let { base ->
        val condition = StateCondition("fragment-mode", "on")
        base.copy(
            states = base.states + StateDef("fragment-mode", listOf("off", "on"), "on"),
            effects = base.effects + Effect.CommitText("fragment-action", "fragment"),
            buttons = base.buttons.map { b -> if (b.id != "status-fixture-key") b else b.copy(
                presentation = Presentation(text = "Probe", contentDescription = "Fragment key"),
                stateVariants = listOf(
                    StateVariant(condition, styleOverride = StyleProperties(cornerRadiusDp = 8f)),
                    StateVariant(condition, bindings = listOf(Binding(Trigger.TAP, "fragment-action"))),
                    StateVariant(condition, presentation = Presentation(text = "Face", contentDescription = "Fragment key", symbol = "copy")),
                )) },
            groups = base.groups.map { if (it.id == "status-fixture-group") it.copy(name = "Fragment keys") else it },
            keyboards = base.keyboards.map { if (it.id == "status-fixture") it.copy(name = "Fragment board", stateIds = listOf("fragment-mode")) else it },
        )
    }

    private fun fragments() = repo.config.draft().workspace!!.buttons.single { it.id == "status-fixture-key" }.stateVariants

    @Test fun anAuthoredLetterMovesTheRealCursorInStepsBeforeRelease() {
        val config = repo.config
        val fixture = statusFixture("a").let { workspace ->
            workspace.copy(
                groups = workspace.groups.map {
                    if (it.id == "status-fixture-group") it.copy(name = "Cursor keys") else it
                } + Group("status-cursor-tools", layoutId = "status-fixture-grid",
                    placements = listOf(Placement("status-fixture-key", 0, 0))),
                keyboards = workspace.keyboards.map {
                    if (it.id == "status-fixture") it.copy(toolbarGroupId = "status-cursor-tools", barSteady = true) else it
                },
                buttons = workspace.buttons.map {
                    if (it.id == "status-fixture-key") it.copy(presentation = Presentation("A")) else it
                },
            )
        }
        assertTrue(config.saveDraftJson(Codec.encode(fixture)) is CheckResult.Checked)
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("Status fixture"); click("Cursor keys"); clickDesc("A, row 1"); clickDesc("Edit key")
        click("Everywhere")
        touchControl("Show More interactions")
        for (direction in listOf("right", "left")) {
            clickDesc("Add a gesture"); clickMenuItem("Drag $direction in steps")
            val distance = if (direction == "right") "18" else "12"
            if (direction == "right") {
                type("Step distance (dp)", "0")
                compose.onNode(hasText("Save") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsNotEnabled()
            }
            type("Step distance (dp)", distance)
            click("Save", inDialog = true)
            see("$distance dp per step")
        }
        waitFor("both authored directions and their effects to be saved") {
            val draft = config.draft().workspace!!
            val bindings = draft.buttons.single { it.id == "status-fixture-key" }.bindings
            listOf(Trigger.DRAG_STEP_LEFT, Trigger.DRAG_STEP_RIGHT).all { trigger ->
                val binding = bindings.singleOrNull { it.trigger == trigger }
                binding?.stepDistanceDp == (if (trigger == Trigger.DRAG_STEP_RIGHT) 18f else 12f) &&
                    draft.effects.any { it is Effect.MoveCursor && it.id == binding.effectId && it.direction == trigger.stepDirection }
            }
        }
        seeDesc("On the keyboard")
        captureEditorStatus("stepped-drag-authoring")

        repo.selectedKeyboardId = "status-fixture"
        host = ActivityScenario.launch(TestHostActivity::class.java)
        waitFor("the actual keyboard to load both authored thresholds and the host insets to settle") {
            var settled = false
            host!!.onActivity { settled = it.imeSettled() }
            var loaded = false
            inst.runOnMainSync {
                val service = TestHooks.ime()
                val session = service?.let(TestHooks::currentSession)
                val key = session?.activeGroup?.keys?.singleOrNull { it.buttonId == "status-fixture-key" }
                loaded = key != null && TestHooks.keyCenterOnScreen(service, "A") != null &&
                    session.face(key).stepDistancesDp == mapOf(Trigger.DRAG_STEP_RIGHT to 18f, Trigger.DRAG_STEP_LEFT to 12f)
            }
            settled && loaded
        }
        assertEquals(ime, shell("settings get secure default_input_method").trim())
        fun selection(): Pair<Int, Int> {
            var selected = -1 to -1
            host!!.onActivity { selected = it.editor.selectionStart to it.editor.selectionEnd }
            return selected
        }
        fun cursorAt(position: Int) = selection() == (position to position)
        host!!.onActivity { activity -> activity.editor.setText("abcdef"); activity.editor.setSelection(2) }
        waitFor("the controlled editor and live input connection agree on the initial cursor") {
            cursorAt(2) && TestHooks.ime()?.currentInputConnection?.getTextBeforeCursor(1, 0)?.toString() == "b"
        }

        val grid = TestHooks.keyboardView(TestHooks.ime()!!)!!
        val density = grid.resources.displayMetrics.density
        var center = imeKey("A")
        var stableSamples = 0
        waitFor("the grid key's screen center to settle") {
            val current = TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "A") }
            stableSamples = if (current != null && current == center) stableSamples + 1 else 0
            if (current != null) center = current
            stableSamples >= 6
        }
        val (x, y) = center
        val received = mutableListOf<String>()
        var firstAction: Int? = null
        val cursorKeys = mutableListOf<Pair<Int, Int>>()
        inst.runOnMainSync {
            grid.setOnTouchListener { view, event ->
                if (firstAction == null) firstAction = event.actionMasked
                val location = IntArray(2).also(view::getLocationOnScreen)
                val samples = (0 until event.historySize).map { index ->
                    "${event.getHistoricalEventTime(index)} at ${event.getHistoricalX(0, index)},${event.getHistoricalY(0, index)}"
                }
                received += "${event.actionMasked} at ${event.eventTime}: local=${event.x},${event.y} raw=${event.rawX},${event.rawY} " +
                    "view=${location.contentToString()} history=$samples"
                false
            }
        }
        host!!.onActivity { activity ->
            activity.editor.setOnKeyListener { _, code, event ->
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)
                    cursorKeys += code to event.action
                false
            }
        }
        fun cursorDiagnostic(): String {
            var diagnostic = ""
            inst.runOnMainSync {
                diagnostic = "injected center=$center grid density=$density application density=${ctx.resources.displayMetrics.density} " +
                    "grid samples=$received, cursor key events=$cursorKeys"
            }
            return diagnostic
        }
        fun expectCursor(position: Int, description: String) {
            try {
                waitFor(description) { cursorAt(position) }
            } catch (failure: AssertionError) {
                throw AssertionError("$description, actual selection=${selection()}, ${cursorDiagnostic()}", failure)
            }
        }
        fun awaitCursorCommands() {
            TestHooks.ime()?.currentInputConnection?.getTextBeforeCursor(1, 0)
            inst.waitForIdleSync()
        }
        fun assertBelowThreshold(description: String) {
            awaitCursorCommands()
            val selected = selection()
            if (selected != (2 to 2)) throw AssertionError("$description, actual selection=$selected, ${cursorDiagnostic()}")
        }
        inst.runOnMainSync {
            val location = IntArray(2).also(grid::getLocationOnScreen)
            val whenDown = SystemClock.uptimeMillis()
            val events = listOf(
                MotionEvent.obtain(whenDown, whenDown, MotionEvent.ACTION_DOWN, x - location[0], y - location[1], 0),
                MotionEvent.obtain(whenDown, whenDown, MotionEvent.ACTION_MOVE, x - location[0] + 14f * density, y - location[1], 0),
                MotionEvent.obtain(whenDown, whenDown, MotionEvent.ACTION_CANCEL, x - location[0] + 14f * density, y - location[1], 0),
            )
            try { events.forEach { assertTrue(grid.dispatchTouchEvent(it)) } }
            finally { events.forEach(MotionEvent::recycle) }
        }
        assertBelowThreshold("A direct 14 dp sample stays below the loaded 18 dp threshold")
        inst.runOnMainSync {
            received.clear()
            cursorKeys.clear()
            firstAction = null
        }
        val down = SystemClock.uptimeMillis()
        val previousTouches = touches()
        inject(MotionEvent.ACTION_DOWN, x, y, down)
        try {
            inst.runOnMainSync { assertEquals("The down reached the keyboard grid", MotionEvent.ACTION_DOWN, firstAction) }
            inject(MotionEvent.ACTION_MOVE, x + 14f * density, y, down)
            assertBelowThreshold("An injected 14 dp sample stays below the loaded 18 dp threshold")
            inject(MotionEvent.ACTION_MOVE, x + 42f * density, y, down)
            expectCursor(4, "two right steps before release")
            inject(MotionEvent.ACTION_MOVE, x + 15f * density, y, down)
            expectCursor(3, "one reverse step before release")
        } finally {
            inject(MotionEvent.ACTION_UP, x + 15f * density, y, down)
            inst.runOnMainSync { grid.setOnTouchListener(null) }
        }
        waitFor("the gesture release to complete") { touches() > previousTouches }
        inst.waitForIdleSync()
        assertTrue(cursorAt(3))
        assertEquals("abcdef", hostText())

        inst.runOnMainSync {
            val view = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val provider = ViewCompat.getAccessibilityDelegate(view)!!.getAccessibilityNodeProvider(view)!!
            val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
            val key = (0 until root.childCount).single { id ->
                provider.createAccessibilityNodeInfo(id)?.contentDescription?.toString() == "A"
            }
            val actions = provider.createAccessibilityNodeInfo(key)!!.actionList.map { it.id }
            assertTrue(R.id.accessibility_drag_step_right in actions)
            assertTrue(R.id.accessibility_drag_step_left in actions)
            assertTrue(provider.performAction(key, R.id.accessibility_drag_step_right, null))
        }
        waitFor("one accessible right step") { cursorAt(4) }
        assertEquals("abcdef", hostText())

        host!!.onActivity { it.editor.setSelection(2) }
        inst.runOnMainSync {
            val view = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val location = IntArray(2).also(view::getLocationOnScreen)
            val localX = x - location[0]
            val localY = y - location[1]
            val time = SystemClock.uptimeMillis()
            fun pointer(action: Int, sample: Long, dx: Float) =
                MotionEvent.obtain(time, sample, action, localX + dx * density, localY, 0)
            val begin = pointer(MotionEvent.ACTION_DOWN, time, 0f)
            val move = pointer(MotionEvent.ACTION_MOVE, time + 5, 42f)
            val up = pointer(MotionEvent.ACTION_UP, time + 15, 15f)
            try {
                move.addBatch(time + 10, localX + 15f * density, localY, 1f, 1f, 0)
                assertEquals(1, move.historySize)
                assertTrue(view.dispatchTouchEvent(begin))
                assertTrue(view.dispatchTouchEvent(move))
                assertTrue(view.dispatchTouchEvent(up))
            } finally {
                listOf(begin, move, up).forEach(MotionEvent::recycle)
            }
        }
        waitFor("batched history preserves the outward steps and reversal") { cursorAt(3) }
        assertEquals("abcdef", hostText())

        fun findTool(view: View?): View? = when {
            view is TextView && view.contentDescription?.toString() == "A" -> view
            view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findTool(view.getChildAt(it)) }
            else -> null
        }
        host!!.onActivity { activity ->
            activity.editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            activity.editor.setSelection(1)
            activity.getSystemService(InputMethodManager::class.java).restartInput(activity.editor)
        }
        waitFor("the toolbar's controlled field declines suggestions") {
            val inputType = TestHooks.ime()?.currentInputEditorInfo?.inputType ?: 0
            (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        }
        waitFor("cursor 1 before testing the toolbar") {
            cursorAt(1) && TestHooks.ime()?.currentInputConnection?.getTextBeforeCursor(1, 0)?.toString() == "a"
        }
        var tool: View? = null
        val toolBounds = Rect()
        waitFor("the same authored letter visibly offered as a toolbar tool") {
            var visible = false
            inst.runOnMainSync {
                tool = findTool(TestHooks.ime()?.let(TestHooks::keyboardView)?.parent as? View)
                visible = tool?.getLocalVisibleRect(toolBounds) == true
            }
            visible
        }
        var toolX = 0f
        var toolY = 0f
        inst.runOnMainSync {
            val chip = checkNotNull(tool)
            val location = IntArray(2).also(chip::getLocationOnScreen)
            toolX = location[0] + toolBounds.exactCenterX()
            toolY = location[1] + toolBounds.exactCenterY()
            val actions = chip.createAccessibilityNodeInfo()!!.actionList.associate { it.id to it.label?.toString() }
            assertTrue(actions[R.id.accessibility_drag_step_right]?.startsWith("Drag right") == true)
            assertTrue(actions[R.id.accessibility_drag_step_left]?.startsWith("Drag left") == true)
        }
        val toolDown = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, toolX, toolY, toolDown)
        try {
            inst.runOnMainSync { assertTrue("The visible tool received the physical down", tool?.isPressed == true) }
            inject(MotionEvent.ACTION_MOVE, toolX + 42f * density, toolY, toolDown)
            expectCursor(3, "two toolbar steps before release")
        } finally {
            inject(MotionEvent.ACTION_CANCEL, toolX + 42f * density, toolY, toolDown)
        }
        inst.waitForIdleSync()
        assertTrue(cursorAt(3))
        assertEquals("abcdef", hostText())
        inst.runOnMainSync {
            val activeChip = checkNotNull(findTool(TestHooks.ime()?.let(TestHooks::keyboardView)?.parent as? View))
            assertTrue(activeChip.performAccessibilityAction(R.id.accessibility_drag_step_right, null))
        }
        expectCursor(4, "one step from the toolbar accessibility action")
    }

    private fun openFragmentEditor() {
        assertTrue(repo.config.saveDraftJson(Codec.encode(fragmentFixture())) is CheckResult.Checked)
        showFragmentEditor()
    }

    private fun showFragmentEditor() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Fragment board"); click("Fragment keys")
        clickDesc("Fragment key, row 1"); clickDesc("Edit key"); click("More settings")
        seeDesc("On the keyboard")
    }

    private fun touchControl(description: String) {
        val matcher = hasContentDescription(description) and hasClickAction()
        try {
            waitFor("the selected fragment control") { exists(matcher) }
        } catch (failure: AssertionError) {
            variantHistoryEvent("missing-control") {
                put("control", description)
                put("mainState", runCatching { main?.state?.name }.getOrNull() ?: JSONObject.NULL)
                put("appWindow", runCatching { ui.rootInActiveWindow?.packageName?.toString() == ctx.packageName }.getOrNull() ?: JSONObject.NULL)
                put("showMoreSettings", runCatching { exists(hasContentDescription("Show More settings")) }.getOrNull() ?: JSONObject.NULL)
                put("hideMoreSettings", runCatching { exists(hasContentDescription("Hide More settings")) }.getOrNull() ?: JSONObject.NULL)
            }
            throw failure
        }
        compose.onNode(matcher).performScrollTo().assertIsDisplayed().performTouchInput { click() }
        compose.waitForIdle()
    }

    private fun variantHistoryEvent(event: String, details: JSONObject.() -> Unit = {}) {
        if (!traceVariantHistory) return
        runCatching {
            val record = JSONObject().apply {
                put("event", event)
                put("timeMs", System.currentTimeMillis())
                val systemDefault = runCatching {
                    Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                }
                put("systemDefault", if (systemDefault.isFailure) "read-error" else systemDefault.getOrNull() ?: JSONObject.NULL)
                details()
            }
            val file = File(ctx.filesDir, "tour/variant-history.jsonl").also { it.parentFile!!.mkdirs() }
            file.appendText("$record\n")
        }
    }

    private fun fragmentCommandHasFinished() = waitFor("the fragment command to finish") {
        exists(hasContentDescription("Undo", substring = true) and hasClickAction() and isEnabled())
    }

    private fun selectedLookFixture(): Workspace {
        val base = Templates.workspace()
        val alpha = Button("selected-look-alpha", presentation = Presentation(text = "Alpha"),
            bindings = listOf(Binding(Trigger.TAP, "selected-look-a")))
        val beta = Button("selected-look-beta", presentation = Presentation(text = "Beta"),
            bindings = listOf(Binding(Trigger.TAP, "selected-look-b")), styleOverride = StyleProperties(background = "#FF1E7D4F"))
        val grid = Layout("selected-look-grid", 2, 2)
        val shared = Group("selected-look-rows", "Ink rows", grid.id, listOf(
            Placement(alpha.id, 0, 0), Placement(beta.id, 0, 1), Placement(alpha.id, 1, 0), Placement(alpha.id, 1, 1)))
        val other = Group("selected-look-other", "Other ink", grid.id, listOf(Placement(alpha.id, 0, 0)))
        val variant = GroupVariant("selected-look-variant", "Alternate ink", shared.id,
            listOf(VariantOverride(alpha.id, trigger = Trigger.TAP, effectId = "selected-look-alt")))
        return base.copy(buttons = base.buttons + listOf(alpha, beta), layouts = base.layouts + grid,
            effects = base.effects + listOf(Effect.CommitText("selected-look-a", "a"), Effect.CommitText("selected-look-b", "b"),
                Effect.CommitText("selected-look-alt", "x")), groups = base.groups + listOf(shared, other),
            groupVariants = base.groupVariants + variant, keyboards = base.keyboards + listOf(
                Keyboard("selected-look-board", "Ink playground", listOf(shared.id, variant.id)),
                Keyboard("selected-look-shared", "Shared ink board", listOf(shared.id, other.id)),
                Keyboard("selected-look-variant-board", "Alternate ink board", listOf(variant.id)),
                Keyboard("selected-look-other-board", "Other ink board", listOf(other.id))))
    }

    private fun openSelectedLookGroup() {
        val checked = repo.config.saveDraftJson(Codec.encode(selectedLookFixture()))
        assertTrue("The synthetic workspace must compile: $checked", checked is CheckResult.Checked)
        showSelectedLookGroup()
    }

    private fun showSelectedLookGroup() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("Ink playground")
        click("Ink rows")
        seeDesc("Alpha, row 1, column 1")
    }

    private fun openLookSetting(change: String) {
        more()
        val look = node(hasText("Look"), "the Look setting").performScrollTo().fetchSemanticsNode()
        val actions = compose.onAllNodes(hasContentDescription(change) and hasClickAction(), useUnmergedTree = true)
        val index = actions.fetchSemanticsNodes().indices.minByOrNull { i ->
            kotlin.math.abs(actions[i].fetchSemanticsNode().boundsInRoot.center.y - look.boundsInRoot.center.y)
        }
        checkNotNull(index)
        actions[index].performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
    }

    @Test fun theExistingLookRoutesSpillAcrossTheGroupOrNeedSeparateHistorySteps() {
        openSelectedLookGroup()
        fun draft() = checkNotNull(repo.config.draft().workspace)
        fun group() = draft().groups.single { it.id == "selected-look-rows" }
        fun colourAt(row: Int, column: Int): String = checkNotNull(repo.config.draft().bundle).keyboard("selected-look-board")
            .groups.getValue("selected-look-rows").keys.single { it.row == row && it.column == column }.base.style.background
        val original = draft()
        val blue = "#FF2B5CC2"
        val baselineColour = colourAt(1, 1)
        val green = colourAt(0, 1)
        touchControl("Alpha, row 1, column 1")
        seeDesc("Alpha, row 1, column 1, selected")
        touchControl("Alpha, row 2, column 1")
        seeDesc("Alpha, row 2, column 1, selected")
        assertFalse(exists(hasContentDescription("Alpha, row 1, column 1, selected")))
        assertEquals(original, draft())

        openLookSetting("Set for this group")
        touchControl("Key colour: Blue")
        waitFor("group-wide blue in the saved draft") { group().styleOverride?.background == blue }
        assertEquals(blue, colourAt(1, 1))
        assertEquals(green, colourAt(0, 1))
        clickDesc("Undo:")
        waitFor("one Undo restores the group look") { draft() == original }
        assertEquals(baselineColour, colourAt(1, 1))

        touchControl("Alpha, row 1, column 1")
        clickDesc("Edit key")
        click("Only this group")
        val copy = "selected-look-alpha-copy"
        waitFor("the scoped copy to occupy one cell") { group().placements.first().buttonId == copy }
        openLookSetting("Set for this key")
        touchControl("Key colour: Blue")
        waitFor("only the detached key is blue") { draft().buttons.single { it.id == copy }.styleOverride?.background == blue }
        assertEquals(blue, colourAt(0, 0))
        assertEquals(baselineColour, colourAt(1, 0))
        assertEquals(baselineColour, colourAt(1, 1))
        clickDesc("Undo:")
        waitFor("Undo removes the colour and retains the copied key") {
            group().placements.first().buttonId == copy && draft().buttons.single { it.id == copy }.styleOverride == null
        }
        clickDesc("Undo:")
        waitFor("the second Undo restores the shared placement") { draft() == original }
    }

    @Test fun aSelectedAppearanceEditReachesOnlyThoseKeyPositionsAndUndoesTogether() {
        openSelectedLookGroup()
        val config = repo.config
        val groupId = "selected-look-rows"
        val original = config.draft().workspace!!
        val originalColours = config.draft().bundle!!.keyboard("selected-look-board").groups.getValue(groupId).keys.map { it.base.style.background }
        val blue = "#FF2B5CC2"
        val targets = listOf("Alpha, row 1, column 1", "Beta, row 1, column 2", "Alpha, row 2, column 1")
        fun selectKeys() { clickDesc("Group options"); clickMenuItem("Select keys") }
        fun savedColours() = config.draft().workspace!!.groups.single { it.id == groupId }.placements.map { it.background }

        selectKeys()
        touchControl(targets.first())
        compose.onNode(hasContentDescription(targets.first())).assertIsOn()
        touchControl(targets.first())
        compose.onNode(hasContentDescription(targets.first())).assertIsOff()
        clickDesc("Cancel key selection")
        assertEquals(original, config.draft().workspace)

        selectKeys()
        touchControl(targets.first())
        touchControl(targets[1])
        clickDesc("Select keys from a list")
        val fromList = hasAnyDescendant(hasText("Row 2 · column 1")) and hasClickAction() and hasAnyAncestor(isDialog())
        compose.onNode(fromList, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertIsOff().performClick().assertIsOn()
        click("Close", inDialog = true)
        see("3 selected", substring = false)
        targets.forEach { compose.onNode(hasContentDescription(it)).assertIsOn() }
        compose.onNode(hasContentDescription("Alpha, row 2, column 2")).assertIsOff()
        captureEditorStatus("selected-colour-grid")
        click("Change key colour")
        see("This applies wherever this group is used.")
        captureEditorStatus("selected-colour-palette")
        touchControl("Key colour: Blue")
        waitFor("the three selected placements save together") { savedColours() == listOf(blue, blue, blue, null) }
        val edited = config.draft().workspace!!
        assertEquals(original.buttons, edited.buttons)
        assertEquals(original.groupVariants, edited.groupVariants)
        val newColours = listOf(blue, blue, blue, originalColours.last())
        seeDesc("On the keyboard")
        verifySelectedLookHost("selected-look-board", newColours, expectedText = "abaa", capture = true)
        verifySelectedLookHost("selected-look-shared", newColours)
        verifySelectedLookHost("selected-look-variant-board", newColours, expectedText = "xbxx")
        verifySelectedLookHost("selected-look-other-board", listOf(originalColours.last()), expectedText = "a")

        showSelectedLookGroup()
        touchControl(targets[1])
        clickDesc("Edit key")
        click("Everywhere")
        more()
        see("This position uses Blue. Change it under Select keys in the group.")
        see("Key definition look")
        seeDesc("Reset definition look")
        assertEquals(edited, config.draft().workspace)
        back()

        clickDesc("Undo:")
        waitFor("one Undo restores the exact draft") { config.draft().workspace == original }
        seeDesc("On the keyboard")
        verifySelectedLookHost("selected-look-board", originalColours)
        showSelectedLookGroup()
        clickDesc("Redo:")
        waitFor("one Redo restores the exact edited draft") { config.draft().workspace == edited }
        seeDesc("On the keyboard")
        verifySelectedLookHost("selected-look-board", newColours)

        showSelectedLookGroup()
        selectKeys()
        touchControl(targets.first())
        touchControl("Alpha, row 2, column 2")
        click("Change key colour")
        see("Key colour: mixed")
        click("Reset", inDialog = true)
        waitFor("Reset clears the selected override and keeps the other edited keys") { savedColours() == listOf(null, blue, blue, null) }
    }

    @Test fun colourSwatchesOwnTheirTouchTargets() {
        openSelectedLookGroup()
        clickDesc("Group options")
        clickMenuItem("Select keys")
        touchControl("Alpha, row 1, column 1")
        click("Change key colour")

        val swatches = listOf("Dark grey", "Grey", "Blue", "Green", "Red", "Purple", "White", "Black")
            .associateWith { colour ->
                compose.onNode(hasContentDescription("Key colour: $colour") and hasClickAction())
            }
        val bounds = swatches.mapValues { (_, swatch) -> swatch.getUnclippedBoundsInRoot() }
        val blue = swatches.getValue("Blue")
        blue.performScrollTo().assertIsDisplayed().performTouchInput {
            // The press is one dp inside the required 48 dp target.
            click(center.copy(x = center.x + 23.dp.toPx()))
        }

        fun firstPositionColour() = repo.config.draft().workspace!!.groups.single { it.id == "selected-look-rows" }
            .placements.first().background

        waitFor("a swatch press saves the first position's colour") { firstPositionColour() != null }
        assertEquals("Blue must own a touch 23 dp right of its centre. Palette bounds: $bounds",
            "#FF2B5CC2", firstPositionColour())
        bounds.forEach { (colour, rect) ->
            assertTrue("$colour must have at least 48 dp of laid-out width and height: $rect",
                (rect.right - rect.left) >= 47.5.dp && (rect.bottom - rect.top) >= 47.5.dp)
            assertTrue("$colour must have a target separate from its neighbours",
                bounds.filterKeys { it != colour }.values.none { neighbour ->
                    rect.left < neighbour.right && neighbour.left < rect.right &&
                        rect.top < neighbour.bottom && neighbour.top < rect.bottom
                })
        }
        clickDesc("Undo:")
        waitFor("Undo clears the first position's colour") { firstPositionColour() == null }
    }

    @Test fun undoOfASelectedKeyMoveClearsTheWholeColourSelection() {
        openSelectedLookGroup()
        val config = repo.config
        val original = config.draft().workspace!!
        touchControl("Alpha, row 1, column 1")
        clickDesc("Key options")
        clickMenuItem("Swap")
        touchControl("Beta, row 1, column 2")
        seeDesc("Beta, row 1, column 1")
        assertTrue(original != config.draft().workspace)

        clickDesc("Group options")
        clickMenuItem("Select keys")
        touchControl("Beta, row 1, column 1")
        touchControl("Alpha, row 2, column 1")
        see("2 selected", substring = false)
        clickDesc("Undo:")
        waitFor("Undo restores the exact original placements") { original == config.draft().workspace }
        see("0 selected", substring = false)
        see("The selected keys changed. Select them again.")
        compose.onNode(hasText("Change key colour")).assertIsNotEnabled()
        compose.onNode(hasContentDescription("Alpha, row 2, column 1")).assertIsOff()
    }

    private fun verifySelectedLookHost(board: String, backgrounds: List<String>, expectedText: String? = null, capture: Boolean = false) {
        main?.close(); main = null
        repo.selectedKeyboardId = board
        host = ActivityScenario.launch(TestHostActivity::class.java)
        try {
            waitFor("Android selects MolliKey and opens the fixture board") {
                var settled = false
                host!!.onActivity { settled = it.imeSettled() }
                settled && shell("settings get secure default_input_method").trim() == ime &&
                    TestHooks.ime()?.let(TestHooks::currentSession)?.keyboard?.id == board
            }
            var positions = emptyList<Rect>()
            waitFor("the active key backgrounds match $backgrounds") {
                inst.runOnMainSync {
                    val provider = TestHooks.ime()?.let(TestHooks::keyboardView)?.accessibilityNodeProvider
                    positions = backgrounds.indices.mapNotNull { i -> provider?.createAccessibilityNodeInfo(i)?.let { info ->
                        Rect().also(info::getBoundsInScreen).takeUnless { it.isEmpty }
                    } }.sortedWith(compareBy({ it.centerY() }, { it.centerX() }))
                }
                val screenshot = ui.takeScreenshot()
                if (screenshot == null) false else try {
                    val matched = positions.size == backgrounds.size && positions.zip(backgrounds).all { (bounds, background) ->
                        screenshot.getPixel(bounds.left + bounds.width() / 5, bounds.centerY()) == android.graphics.Color.parseColor(background)
                    }
                    if (matched && capture) saveCapture(screenshot, "selected-colour-ime")
                    matched
                } finally { screenshot.recycle() }
            }
            if (expectedText != null) {
                for (bounds in positions) injectTap(bounds.exactCenterX(), bounds.exactCenterY())
                waitFor("the original actions commit in grid order") { hostText() == expectedText }
            }
        } finally {
            host!!.close()
            host = null
        }
    }

    @Test fun tapAndHoldCanBeAuthoredAsNewLineAndSendMessage() {
        val config = repo.config
        val holdThreshold = 2600L
        val fixture = statusFixture("base").let { workspace ->
            workspace.copy(
                groups = workspace.groups.map {
                    if (it.id == "status-fixture-group") it.copy(name = "Interaction keys") else it
                },
                buttons = workspace.buttons.map {
                    if (it.id == "status-fixture-key") it.copy(interaction = InteractionTiming(longPressMs = holdThreshold)) else it
                },
            )
        }
        assertTrue(config.saveDraftJson(Codec.encode(fixture)) is CheckResult.Checked)
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("Status fixture"); click("Interaction keys"); clickDesc("Probe, row 1"); clickDesc("Edit key")
        see("On tap")
        captureEditorStatus("key-interactions-entry")
        assertFalse(exists(hasContentDescription("Add a gesture", substring = true)))
        touchControl("Show More interactions")
        clickDesc("Change")
        click("New line")
        waitFor("the literal line break saved to the draft") {
            val draft = config.draft().workspace!!
            val tap = draft.buttons.single { it.id == "status-fixture-key" }.bindings.single()
            draft.effects.any { it == Effect.CommitText(tap.effectId, "\n") }
        }
        clickDesc("Add a gesture"); clickMenuItem("Long-press")
        click("Send message", inDialog = true); click("Save", inDialog = true)
        see("Long-press: Send message", substring = false)
        seeDesc("On the keyboard")
        captureEditorStatus("key-interactions")

        repo.selectedKeyboardId = "status-fixture"
        host = ActivityScenario.launch(TestHostActivity::class.java)
        val actions = mutableListOf<Int>()
        fun configureField(advertised: Int) {
            host!!.onActivity { activity ->
                activity.editor.imeOptions = advertised or EditorInfo.IME_FLAG_NO_ENTER_ACTION
                activity.editor.setOnEditorActionListener { _, action, _ -> actions.add(action); true }
                activity.getSystemService(InputMethodManager::class.java).restartInput(activity.editor)
            }
            waitFor("the real keyboard settles with the host field action") {
                val service = TestHooks.ime()
                var settled = false
                host!!.onActivity { settled = it.imeSettled() }
                settled && service?.let { TestHooks.keyCenterOnScreen(it, "Probe") } != null &&
                    service.currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) == advertised
            }
        }

        assertEquals(ime, shell("settings get secure default_input_method").trim())
        configureField(EditorInfo.IME_ACTION_SEND)
        inst.runOnMainSync {
            val view = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val provider = ViewCompat.getAccessibilityDelegate(view)!!.getAccessibilityNodeProvider(view)!!
            val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
            val key = (0 until root.childCount).mapNotNull(provider::createAccessibilityNodeInfo)
                .single { it.contentDescription?.toString() == "Probe" }
            val labels = key.actionList.associate { it.id to it.label?.toString() }
            assertEquals("Inserts a new line", labels[AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK.id])
            assertEquals("Send message", labels[AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK.id])
        }
        pressKey("Probe")
        waitFor("tap reaches the host as a literal line break") { hostText() == "\n" }
        host!!.onActivity { assertTrue(actions.isEmpty()) }
        pressKey("Probe", holdMs = holdThreshold + 200)
        waitFor("hold sends exactly one Android editor action") {
            var sent = false
            host!!.onActivity { sent = actions == listOf(EditorInfo.IME_ACTION_SEND) }
            sent
        }
        assertEquals("\n", hostText())

        configureField(EditorInfo.IME_ACTION_DONE)
        pressKey("Probe", holdMs = holdThreshold + 200)
        waitFor("a visible refusal on a field without Send") {
            var visible = false
            inst.runOnMainSync {
                val target = "This field doesn't offer Send to the keyboard"
                val root = TestHooks.ime()?.window?.window?.decorView
                fun hasVisibleText(v: View?): Boolean {
                    if (v == null) return false
                    if (v is TextView && v.isShown && v.text?.toString() == target) return true
                    if (v is ViewGroup) {
                        for (i in 0 until v.childCount) if (hasVisibleText(v.getChildAt(i))) return true
                    }
                    return false
                }
                visible = target in TestHooks.ime()?.let(TestHooks::bar).orEmpty() || hasVisibleText(root)
            }
            visible
        }
        host!!.onActivity { assertEquals(listOf(EditorInfo.IME_ACTION_SEND), actions) }
        assertEquals("\n", hostText())

        val (x, y) = imeKey("Probe")
        var touchedBefore = 0
        inst.runOnMainSync { touchedBefore = TestHooks.touchesStarted(TestHooks.keyboardView(TestHooks.ime()!!)!!) }
        val started = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, x, y, started)
        try {
            inst.runOnMainSync {
                val view = TestHooks.keyboardView(TestHooks.ime()!!)!!
                assertEquals("the old input received the initial touch", touchedBefore + 1, TestHooks.touchesStarted(view))
            }
            configureField(EditorInfo.IME_ACTION_SEND)
            val untilDeadline = started + holdThreshold - SystemClock.uptimeMillis()
            assertTrue("the host restarted before the held key's deadline", untilDeadline > 0)
            SystemClock.sleep(untilDeadline + 200)
        } finally {
            inject(MotionEvent.ACTION_UP, x, y, started)
        }
        TestHooks.ime()?.currentInputConnection?.getTextBeforeCursor(1, 0)
        inst.waitForIdleSync()
        host!!.onActivity { assertEquals("a previous field's hold cannot send", listOf(EditorInfo.IME_ACTION_SEND), actions) }
        assertEquals("\n", hostText())
    }

    @Test fun fragmentPayloadControlsChangeAndResetOnlyTheirSelectedRow() {
        openFragmentEditor()
        val original = fragments()
        touchControl("Text when fragment-mode = on, variant 3")
        type("Text (empty = inherited)", "Changed")
        click("Save", inDialog = true)
        val words = original[2].copy(presentation = original[2].presentation!!.copy(text = "Changed"))
        waitFor("only the selected words change") { fragments() == original.take(2) + words }
        touchControl("Tap when fragment-mode = on, variant 2")
        clickMenuItem("Tap…")
        type("Text", "changed action"); click("Save", inDialog = true)
        waitFor("the selected action changes") {
            val binding = fragments()[1].bindings!!.single()
            repo.config.draft().workspace!!.effects.any { it == Effect.CommitText(binding.effectId, "changed action") }
        }
        val action = fragments()[1]
        assertEquals(listOf(original[0], action, words), fragments())
        seeDesc("On the keyboard")
        captureEditorStatus("variant-rows")
        typeStatusFixture("changed action", label = "Changed")
        main?.close(); main = null
        showFragmentEditor()
        assertEquals("Reopening must retain the edited rows", listOf(original[0], action, words), fragments())

        touchControl("Reset look when fragment-mode = on, variant 1")
        waitFor("clearing the only look removes only its row") { fragments() == listOf(action, words) }
        clickDesc("Undo"); waitFor("Undo restores the look row") { fragments() == listOf(original[0], action, words) }
        clickDesc("Redo"); waitFor("Redo removes only the look row") { fragments() == listOf(action, words) }
        clickDesc("Undo"); waitFor("the three selected rows are restored") { fragments() == listOf(original[0], action, words) }

        touchControl("Reset text when fragment-mode = on, variant 3")
        val resetWords = words.copy(presentation = words.presentation!!.copy(text = null))
        waitFor("only words reset, retaining symbol and voice") { fragments() == listOf(original[0], action, resetWords) }
        clickDesc("Undo"); waitFor("Undo restores only the words") { fragments() == listOf(original[0], action, words) }
        clickDesc("Redo"); waitFor("Redo restores only the words reset") { fragments() == listOf(original[0], action, resetWords) }
        touchControl("Reset tap when fragment-mode = on, variant 2")
        waitFor("clearing the only action removes only its row") { fragments() == listOf(original[0], resetWords) }
        clickDesc("Undo"); waitFor("Undo restores only the action row") { fragments() == listOf(original[0], action, resetWords) }
        clickDesc("Redo"); waitFor("Redo removes only the action row") { fragments() == listOf(original[0], resetWords) }

        touchControl("Remove when fragment-mode = on, variant 2")
        waitFor("Remove deletes only the selected later row") { fragments() == listOf(original[0]) }
        clickDesc("Undo"); waitFor("Undo restores the removed later row") { fragments() == listOf(original[0], resetWords) }
        clickDesc("Redo"); waitFor("Redo retains the other matching row") { fragments() == listOf(original[0]) }
        seeDesc("On the keyboard")
        typeStatusFixture("base", label = "Probe")
    }

    @Test fun staleFragmentDialogsCannotOverwriteChangedOrShiftedRows() {
        openFragmentEditor()
        touchControl("Text when fragment-mode = on, variant 3")
        type("Text (empty = inherited)", "stale words")
        assertTrue(repo.config.edit { w -> w.copy(buttons = w.buttons.map { b ->
            if (b.id != "status-fixture-key") b else b.copy(stateVariants = b.stateVariants.mapIndexed { i, v ->
                if (i == 2) v.copy(condition = StateCondition("fragment-mode", "off"), presentation = v.presentation!!.copy(text = "newer")) else v
            })
        }) } is dev.mollikey.core.config.EditResult.Applied)
        val newer = repo.config.draftJson()
        val generation = repo.config.active().generation
        val undo = repo.config.undoLabel()
        compose.waitForIdle()
        compose.onNode(hasText("When fragment-mode = on") and hasAnyAncestor(isDialog())).assertExists()
        click("Save", inDialog = true)
        fragmentCommandHasFinished()
        assertEquals(newer, repo.config.draftJson()); assertEquals(undo, repo.config.undoLabel())
        assertEquals(generation, repo.config.active().generation)
        try {
            see("This variant has changed.")
            seeDesc("Saved; the keyboard still has the previous version")
            captureEditorStatus("variant-stale")
        } finally {
            assertEquals(newer, repo.config.draftJson()); assertEquals(undo, repo.config.undoLabel())
            assertEquals(generation, repo.config.active().generation)
        }

        clickDesc("Saved; the keyboard still has the previous version")
        seeDesc("On the keyboard")
        assertFalse("Retry clears the old refusal", exists(hasText("This variant has changed.", substring = true)))
        assertEquals(newer, repo.config.draftJson())

        main!!.close(); main = null
        openFragmentEditor()
        touchControl("Tap when fragment-mode = on, variant 2")
        clickMenuItem("Tap…")
        type("Text", "stale action")
        assertTrue(repo.config.edit { w -> w.copy(buttons = w.buttons.map { b ->
            if (b.id != "status-fixture-key") b else b.copy(stateVariants = b.stateVariants.drop(1))
        }) } is dev.mollikey.core.config.EditResult.Applied)
        val shifted = repo.config.draftJson()
        val shiftedUndo = repo.config.undoLabel()
        val shiftedGeneration = repo.config.active().generation
        click("Save", inDialog = true)
        fragmentCommandHasFinished()
        assertEquals(shifted, repo.config.draftJson()); assertEquals(shiftedUndo, repo.config.undoLabel())
        assertEquals(shiftedGeneration, repo.config.active().generation)
        try {
            see("This variant has changed.")
        } finally {
            assertEquals(shifted, repo.config.draftJson()); assertEquals(shiftedUndo, repo.config.undoLabel())
            assertEquals(shiftedGeneration, repo.config.active().generation)
        }
        touchControl("Text when fragment-mode = on, variant 2")
        type("Text (empty = inherited)", "Fresh")
        click("Save", inDialog = true)
        waitFor("a current row can still be edited") { fragments().last().presentation?.text == "Fresh" }
        seeDesc("On the keyboard")
        assertFalse("A successful edit clears the old refusal", exists(hasText("This variant has changed.", substring = true)))
    }

    @Test fun aSavedFragmentEditStillShowsItsPublicationFailure() {
        val config = repo.config
        assertTrue(config.saveDraftJson(Codec.encode(fragmentFixture())) is CheckResult.Checked)
        assertTrue(config.activate() is ActivateResult.Activated)
        val previous = config.active()
        val original = fragments()
        val blocker = File(ctx.filesDir, "mollikey/.ACTIVE.tmp")
        assertTrue("Could not install the isolated fixture write blocker", blocker.mkdir())
        try {
            showFragmentEditor()
            touchControl("Text when fragment-mode = on, variant 3")
            type("Text (empty = inherited)", "Published face")
            click("Save", inDialog = true)
            val changed = original[2].copy(presentation = original[2].presentation!!.copy(text = "Published face"))
            waitFor("the successful command saves exactly its selected row") { fragments() == original.take(2) + changed }
            val saved = config.draftJson()
            val warning = "Saved; the keyboard still has the previous version. Try again"
            seeDesc(warning)
            see("Your changes are saved. The keyboard still uses the previous version. Try again.", substring = false)
            assertFalse(exists(hasText(".ACTIVE.tmp", substring = true)))
            assertEquals(previous, config.active())
            assertEquals(saved, config.draftJson())
            captureEditorStatus("variant-publication")
            assertTrue("Could not lift the isolated fixture write blocker", blocker.delete())
            clickDesc(warning)
            seeDesc("On the keyboard")
            assertEquals(saved, config.draftJson())
            assertFalse(previous.generation == config.active().generation)
            typeStatusFixture("fragment", label = "Published face")
        } finally {
            if (blocker.isDirectory) blocker.delete()
        }
    }

    private fun statusFixture(output: String): Workspace = Templates.workspace().let { base ->
        val key = Button("status-fixture-key", presentation = Presentation("Probe"),
            bindings = listOf(Binding(Trigger.TAP, "status-fixture-text")))
        base.copy(
            layouts = base.layouts + Layout("status-fixture-grid", 1, 1),
            groups = base.groups + Group("status-fixture-group", layoutId = "status-fixture-grid",
                placements = listOf(Placement(key.id, 0, 0))),
            keyboards = base.keyboards + Keyboard("status-fixture", "Status fixture", listOf("status-fixture-group")),
            buttons = base.buttons + key,
            effects = base.effects + Effect.CommitText("status-fixture-text", output),
        )
    }

    private fun captureEditorStatus(state: String) {
        compose.waitForIdle()
        ui.waitForIdle(400, 5000)
        assertEquals(ctx.packageName, ui.rootInActiveWindow?.packageName?.toString())
        val screenshot = checkNotNull(ui.takeScreenshot())
        try {
            saveCapture(screenshot, state)
        } finally {
            screenshot.recycle()
        }
    }

    private fun saveCapture(screenshot: android.graphics.Bitmap, state: String) {
        val file = File(ctx.filesDir, "tour/editor-draft-$state.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use { assertTrue(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun publishStatusFixture(output: String): dev.mollikey.core.config.ActiveConfiguration {
        val config = repo.config
        assertTrue(config.saveDraftJson(Codec.encode(statusFixture(output))) is CheckResult.Checked)
        assertTrue(config.activate() is ActivateResult.Activated)
        return config.active()
    }

    private fun typeStatusFixture(expected: String, keyboard: String = "status-fixture", label: String = "Probe") {
        repo.selectedKeyboardId = keyboard
        host = ActivityScenario.launch(TestHostActivity::class.java)
        try {
            variantHistoryEvent("typing-host-launched")
            var lastObserved: Result<String>? = null
            try {
                waitFor("Android selects MolliKey") {
                    if (!traceVariantHistory) return@waitFor shell("settings get secure default_input_method").trim() == ime
                    val read = runCatching { shell("settings get secure default_input_method").trim() }
                    lastObserved = read
                    read.getOrThrow() == ime
                }
            } catch (failure: AssertionError) {
                variantHistoryEvent("typing-host-ime-timeout") {
                    put("shellDefault", lastObserved?.getOrNull() ?: JSONObject.NULL)
                    put("shellError", lastObserved?.exceptionOrNull()?.javaClass?.simpleName ?: JSONObject.NULL)
                    put("hostState", runCatching { host?.state?.name }.getOrNull() ?: JSONObject.NULL)
                    var focused: Boolean? = null
                    var settled: Boolean? = null
                    runCatching { host?.onActivity { focused = it.editor.hasFocus(); settled = it.imeSettled() } }
                    put("fieldFocused", focused ?: JSONObject.NULL)
                    put("imeSettled", settled ?: JSONObject.NULL)
                }
                throw failure
            }
            variantHistoryEvent("typing-host-ime-confirmed") {
                put("shellDefault", lastObserved?.getOrNull() ?: JSONObject.NULL)
            }
            var last: Pair<Float, Float>? = null
            var still = 0
            waitFor("the running status fixture to settle") {
                var settled = false
                host!!.onActivity { settled = it.imeSettled() }
                val at = TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, label) }
                still = if (settled && at != null && at == last) still + 1 else 0
                last = at
                still >= 8
            }
            pressKey(label)
            assertEquals(expected, hostText())
        } finally {
            host!!.close()
            host = null
        }
    }

    private fun useInHost(keyboardName: String, imageAssetSha: String, soundSha: String) {
        host = ActivityScenario.launch(TestHostActivity::class.java)
        try {
            waitFor("the authored keyboard in the IME", 30000) { TestHooks.ime()?.let(TestHooks::currentSession)?.keyboard?.name == keyboardName && TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "hi") } != null }
        } catch (e: AssertionError) {
            var diag = ""
            inst.runOnMainSync { val s = TestHooks.ime()?.let(TestHooks::currentSession)
                diag = "service=${TestHooks.ime() != null} session=${s?.keyboard?.id}/${s?.keyboard?.name} selected=${repo.selectedKeyboardId} " +
                    "active keyboards=${repo.config.active().bundle.keyboards.map { it.id }} gen=${repo.config.active().generation}" }
            throw AssertionError("The authored keyboard isn't in the IME: $diag")
        }
        var last: Pair<Float, Float>? = null; var still = 0
        waitFor("the keyboard to settle") { val c = TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "hi") }; still = if (c != null && c == last) still + 1 else 0; last = c; still >= 8 }

        inst.runOnMainSync {
            val s = TestHooks.currentSession(TestHooks.ime()!!)!!
            val key = s.activeGroup.keys.single { s.face(it).presentation.text == "hi" }
            assertTrue("the authored long press reaches the running keyboard",
                dev.mollikey.core.model.Trigger.LONG_PRESS in s.face(key).bindings)
            assertTrue("the hold exceeds the running key's deadline", key.timing.longPressMs in 1L..1200L)
        }
        pressKey("hi"); assertEquals("TAP types its text", "hi", hostText())
        pressKey("hi", holdMs = 1200); assertEquals("LONG_PRESS types its own text", "hihello", hostText())
        pressKey("sun"); assertEquals("hihello☀", hostText())
        pressKey("del", holdMs = 1500)
        assertTrue("REPEAT deletes several while held: '${hostText()}'", hostText().length <= "hihello☀".length - 3 && "hihello☀".startsWith(hostText()))
        pressKey("mode")
        imeKey("MODE!")                                                     // the state variant shows while the state is on
        val silenced = (ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager).ringerMode !=
            android.media.AudioManager.RINGER_MODE_NORMAL
        if (silenced) {
            // A silenced phone plays no key sounds (by design): the key's resolved feedback must still be the user's sound,
            // and nothing may play.
            var cue: String? = null
            inst.runOnMainSync { val s = TestHooks.currentSession(TestHooks.ime()!!)!!; cue = s.activeGroup.keys.first { s.face(it).presentation.text == "hi" }.feedback.soundAssetId }
            assertEquals("the key's sound is the user's", soundSha, repo.config.active().bundle.assets[cue]?.sha256)
            pressKey("hi"); assertNull("silenced: no key sound", TestHooks.ime()?.let(TestHooks::lastFeedbackSound))
        } else {
            var played: String? = null
            waitFor("the authored sound to play", 10000) { pressKey("hi"); played = TestHooks.ime()?.let(TestHooks::lastFeedbackSound); played != null }
            assertEquals("the user sound plays as key feedback", soundSha, repo.config.active().bundle.assets[played]?.sha256)
        }
        var shown: String? = null
        inst.runOnMainSync { val s = TestHooks.currentSession(TestHooks.ime()!!)!!; shown = s.face(s.activeGroup.keys.first { s.face(it).presentation.text == "sun" }).presentation.imageAssetId }
        assertEquals("the user picture is on the key", imageAssetSha, repo.config.active().bundle.assets[shown]?.sha256)
        host!!.close(); host = null
    }

    /** Click the element announced as [desc] (grid cells and keys are named for screen readers, not by visible text). */
    private fun clickDesc(desc: String) {
        step("click [$desc]")
        val m = hasContentDescription(desc, substring = true) and hasClickAction() and isEnabled()
        waitFor("[$desc]") { exists(m) }
        compose.onAllNodes(m, useUnmergedTree = true).onFirst().also { runCatching { it.performScrollTo() } }.performClick(); compose.waitForIdle()
    }
    /** "Advanced: edit as JSON", then Reset: the built-in keyboards only. */
    private fun resetDraft() {
        clickDesc("More options"); clickMenuItem("Advanced: edit as JSON")
        click("Reset…"); click("Reset draft", inDialog = true); see("Draft reset.", timeoutMs = 30000); clickDesc("Back")
    }
    private fun more() = clickDesc("Show More settings")
    /** The "Back to parent" row: back one level, as a person taps it. */
    private fun back() {
        step("back")
        val m = hasContentDescription("Back to ", substring = true) and hasClickAction() and !hasAnyAncestor(isDialog())
        waitFor("a back row") { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(m).onFirst().performClick(); compose.waitForIdle()
    }
    /** Apply once the bar offers it (it appears only while the keyboard lacks the saved changes). */
    /** Choose this keyboard to type with (changes reach the keyboard by themselves, D46). */
    private fun useThisKeyboard() {
        compose.waitForIdle()
        val ready = hasContentDescription("Use this keyboard") and hasClickAction() and isEnabled()
        val chosen = hasContentDescription("You type with this keyboard", substring = true)
        waitFor("keyboard choice ready") { exists(ready) || exists(chosen) }
        if (exists(ready)) clickDesc("Use this keyboard")
        seeDesc("You type with this keyboard")
    }

    /**
     * The owner's journey (D43, D45), human-style, through the UI only: New key (Library) → New group with that key →
     * more new keys in its "+" cells → New keyboard from that group (Keyboards) → use it → type. No JSON, no built-in key
     * or group, no service call to build anything. Then the advanced features (pictures, sound, long-press, repeat, a
     * state, a theme, feedback, a language) through "More settings", export, reset, import, and the same typing again.
     */
    @Test fun aKeyboardBuiltFromNothingThroughTheUiWorksSurvivesExportAndImport() {
        val png = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
            .apply { eraseColor(0xFFF0A000.toInt()) }.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val wav = run {
            val n = 3000; val data = ByteArray(n * 2) { i -> val v = ((i / 2) % 16 - 8) * 3000; if (i % 2 == 0) v.toByte() else (v shr 8).toByte() }
            fun le(v: Int, k: Int) = ByteArray(k) { (v shr (8 * it)).toByte() }
            "RIFF".toByteArray() + le(36 + data.size, 4) + "WAVEfmt ".toByteArray() + le(16, 4) + le(1, 2) + le(1, 2) +
                le(16000, 4) + le(32000, 4) + le(2, 2) + le(16, 2) + "data".toByteArray() + le(data.size, 4) + data
        }
        val sunFile = File(ctx.cacheDir, "sun.png").apply { writeBytes(png) }
        val dingFile = File(ctx.cacheDir, "ding.wav").apply { writeBytes(wav) }
        val pngSha = dev.mollikey.core.assets.AssetIngest.sha256(png); val wavSha = dev.mollikey.core.assets.AssetIngest.sha256(wav)
        val builtIn = dev.mollikey.core.templates.Templates.workspace()

        main = ActivityScenario.launch(MainActivity::class.java)
        resetDraft()

        // 1. A key on its own, from the Library; a long-press under More interactions.
        click("Library"); click("Keys"); click("New key")
        type("Label", "hi", inDialog = false); click("Create"); see("Created the key “hi”")
        clickDesc("Show More interactions"); clickDesc("Add a gesture"); clickMenuItem("Long-press")
        type("Text", "hello"); click("Save", inDialog = true); see("Gesture saved.")

        // 2. A group whose first key is that key; its grid made 1×4 on the group's page.
        back(); back(); click("Groups"); click("New group")
        type("Name", "Cert", inDialog = false)
        clickDesc("Use a key you already have"); click("hi", inDialog = true)
        click("Create"); see("Created the group “Cert”")
        clickDesc("Change size"); click("Other", inDialog = true); type("Rows", "1"); type("Columns", "4"); click("Save", inDialog = true); see("The grid is now 1 × 4")

        // 3. More keys, each made in an empty cell of the grid.
        clickDesc("add a key at row 1, column 2"); click("New key", inDialog = true)
        type("Label", "sun", inDialog = false); type("Text", "☀", inDialog = false); click("Create"); see("Created “sun”")
        clickDesc("add a key at row 1, column 3"); click("New key", inDialog = true)
        type("Label", "del", inDialog = false); clickDesc("Change"); click("Delete"); click("Create"); see("Created “del”")
        clickDesc("add a key at row 1, column 4"); click("New key", inDialog = true)
        type("Label", "mode", inDialog = false); clickDesc("Change"); click("Nothing"); click("Create"); see("Created “mode”")
        more(); clickDesc("Spacing and direction")
        type("Gap between keys", "6"); type("Edge padding", "10"); click("Save", inDialog = true); see("Spacing saved")

        // 4. A keyboard that starts in that group.
        click("Keyboards"); click("New keyboard")
        type("Name", "Cert board", inDialog = false)
        clickDesc("Start from a group you already have"); click("Cert", inDialog = true)
        click("Create"); see("Created the keyboard “Cert board”")
        val ws = repo.config.draft().workspace!!
        val group = ws.groups.single { it.id == ws.keyboards.single { k -> k.name == "Cert board" }.groupIds.single() }
        assertTrue("built from new objects only: no built-in group or key", group.id !in builtIn.groups.map { it.id } &&
            group.placements.none { p -> p.buttonId in builtIn.buttons.map { it.id } })

        // Pictures and sounds live in the Library; the Keyboards tab keeps its place meanwhile.
        click("Library"); click("Library"); click("Pictures & sounds")   // the tab kept its place; tapping it again goes to its start
        pickerReturns(sunFile, Intent.ACTION_OPEN_DOCUMENT); clickDesc("Add image"); type("Name", "Sun"); click("OK", inDialog = true); see("Added 'Sun'")
        pickerReturns(dingFile, Intent.ACTION_OPEN_DOCUMENT); clickDesc("Add sound"); type("Name", "Ding"); click("OK", inDialog = true); see("Added 'Ding'")
        click("Keyboards"); see("Cert board"); seeDesc("Use this keyboard")

        // Keyboard-wide settings under More settings: a state, a theme, feedback with the sound, a language.
        more()
        clickDesc("New state"); type("Id", "loud"); type("Values", "off, on"); click("Sticky", inDialog = true); click("Create", inDialog = true); see("Defined loud")
        clickDesc("New theme"); type("Name", "Cert theme"); click("OK", inDialog = true); see("Created and chose Cert theme")
        click("New settings…")
        type("Name", "Cert feedback"); click("OK", inDialog = true); see("Created and chose Cert feedback")
        click("Change these settings…")
        compose.onAllNodes(hasText("On") and hasAnyAncestor(isDialog()))[2].performScrollTo().performClick()   // Sound: On
        click("Ding", inDialog = true); click("Save", inDialog = true); see("Shared feedback saved")
        click("New language…")
        type("Name", "Cert language"); type("Language code", "en"); click("Create", inDialog = true); see("Created and chose Cert language")
        click("Change this language…"); click("Latin (left to right)", inDialog = true); see("Writing systems set"); click("Done", inDialog = true)

        // Keys, opened from the group's grid: a picture and a shared style, a repeat, a state switch with its own face.
        click("Cert"); clickDesc("sun, row 1"); clickDesc("Edit key")
        more(); click("Sun"); see("Picture saved")
        // Look, feedback and timing each show what applies and where from; the editor opens to set it for this key (D47).
        see("↑ the defaults"); clickDesc("Set for this key")
        click("New style…"); type("Name", "Cert style"); click("OK", inDialog = true); see("Created and chose Cert style")
        back(); clickDesc("del, row 1"); clickDesc("Edit key")
        clickDesc("Show More interactions"); click("Repeat while held"); see("Repeats while held")
        back(); clickDesc("mode, row 1"); clickDesc("Edit key")
        clickDesc("Change"); clickDesc("Something else"); see("Tap does…")
        compose.onAllNodes(hasText("Type text") and hasClickAction() and hasAnyAncestor(isDialog())).onLast().performClick()
        clickMenuItem("Switch a state"); click("loud", inDialog = true); click("Save", inDialog = true)
        // The key saves by itself shortly after the change (D46): its tap now switches "loud" in the draft.
        waitFor("the mode key to save its switch") {
            val w = repo.config.draft().workspace ?: return@waitFor false
            val mode = w.buttons.firstOrNull { it.presentation.text == "mode" } ?: return@waitFor false
            mode.bindings.any { b -> w.effects.any { e -> e.id == b.effectId && (e is dev.mollikey.core.model.Effect.ToggleState || e is dev.mollikey.core.model.Effect.SetState) } }
        }
        more(); clickDesc("Show something else in a state")
        val loudOn = hasContentDescription("loud = on") and hasClickAction() and hasAnyAncestor(isDialog())
        node(loudOn, "the loud = on condition").performScrollTo().performClick()
        compose.onNode(loudOn).assertIsSelected()
        type("What it shows then", "MODE!"); click("Add", inDialog = true); see("Saved.")
        back(); back()
        // The theme uses the new style for its keys.
        seeDesc("Use this keyboard"); more(); clickDesc("Edit theme")
        compose.onAllNodes(hasText("Use a different style") and hasAnyAncestor(isDialog()))[2].performScrollTo().performClick()   // the Keys slot
        clickMenuItem("Cert style")
        // The result bar is intentionally hidden while a soft keyboard is visible. Require the saved outcome instead.
        waitFor("the theme to save its key style") {
            val w = repo.config.draft().workspace ?: return@waitFor false
            val style = w.styleProfiles.singleOrNull { it.name == "Cert style" } ?: return@waitFor false
            w.themes.singleOrNull { it.name == "Cert theme" }?.buttonStyleId == style.id
        }
        click("Done", inDialog = true)

        // Use it: changes are already on the keyboard; one button makes it the keyboard you type with.
        useThisKeyboard()
        step("closing the editor"); main!!.close(); main = null
        step("using it in a host field")
        useInHost("Cert board", pngSha, wavSha)

        // Export from the keyboard's page, reset everything authored, wipe the owned files, import, and the same again.
        val exported = File(ctx.cacheDir, "cert.mollikey").apply { delete() }
        main = ActivityScenario.launch(MainActivity::class.java)
        click("Cert board")
        pickerReturns(exported, Intent.ACTION_CREATE_DOCUMENT); clickDesc("Keyboard options"); clickMenuItem("Export"); see("Exported")
        assertTrue("the archive was written", exported.length() > 0)
        resetDraft(); click("Keyboards")
        File(ctx.filesDir, "mollikey/assets/user").deleteRecursively()
        sunFile.delete(); dingFile.delete()
        pickerReturns(exported, Intent.ACTION_OPEN_DOCUMENT); click("Import"); see("Imported")
        seeDesc("On the keyboard")
        click("Cert board"); useThisKeyboard()
        main!!.close(); main = null
        useInHost("Cert board", pngSha, wavSha)
    }
}
