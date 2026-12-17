package dev.mollikey.app

import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityViewCheckResult
import com.google.android.apps.common.testing.accessibility.framework.checks.TouchTargetSizeCheck
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import org.hamcrest.Description
import org.hamcrest.TypeSafeMatcher
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.data.Repository
import dev.mollikey.app.ui.MainActivity
import dev.mollikey.core.model.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * D46, D57 through the UI only: a built-in is changed in place and Restore original puts it back, a copy stays optional; a template keyboard; a
 * group no key opens is flagged and fixed in one tap; a key is dragged on the grid, undone and redone; your own key is
 * deleted, and deleting a group a key still opens is refused with the reason. Each change also reaches the keyboard by itself (no Apply step).
 */
@RunWith(AndroidJUnit4::class)
class EditorPhaseOneUiTest {
    @get:org.junit.Rule val clipboardSafety = DeviceClipboardSafety()
    @get:Rule val compose = createEmptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val repo get() = Repository.get(ctx)
    private val draft = File(ctx.filesDir, "mollikey/workspace.json")
    private var main: ActivityScenario<MainActivity>? = null

    // Accessibility Test Framework checks (touch targets, labels, contrast) run on every action these tests perform.
    @Before fun freshDraft() {
        if (InstrumentationRegistry.getArguments().getString("preserveDeviceClipboard") == "true") repo.clipboardChips = false
        draft.delete()
        compose.enableAccessibilityChecks(AccessibilityValidator().setRunChecksFromRootView(true).setSuppressingResultMatcher(keyboardShapedKey))
    }

    /**
     * The one accepted exception to 48 dp: a key on the group grid is drawn at keyboard size so the grid looks like the
     * keyboard (about 38 dp wide, as Gboard's keys), and every grid move is also a screen-reader action (D71). ATF gets no
     * names for Compose nodes, so a key is told by its shape: the full 48 dp tall and at least 24 dp wide (WCAG 2.2 SC
     * 2.5.8). Anything shorter than 48 dp, or narrower than 24 dp, still fails.
     */
    private val keyboardShapedKey = object : TypeSafeMatcher<AccessibilityViewCheckResult>() {
        override fun describeTo(d: Description) { d.appendText("a keyboard-shaped target: 48 dp tall, at least 24 dp wide") }
        override fun matchesSafely(r: AccessibilityViewCheckResult): Boolean {
            if (r.accessibilityHierarchyCheck != TouchTargetSizeCheck::class.java) return false
            val b = r.element?.boundsInScreen ?: return false
            val density = ctx.resources.displayMetrics.density
            return b.height / density >= 47.5f && b.width / density >= 24
        }
    }

    @After fun close() { main?.close() }

    /** Opt-in investigation metadata only: no field contents, labels, clipboard or personal configuration. */
    private fun captureEditTimeout() {
        if (InstrumentationRegistry.getArguments().getString("editorTrace") != "true") return
        val data = org.json.JSONObject().put("uptimeMillis", SystemClock.uptimeMillis())
        fun nodes(m: SemanticsMatcher): org.json.JSONArray = org.json.JSONArray().also { list ->
            compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().forEach { n ->
                list.put(org.json.JSONObject()
                    .put("bounds", n.boundsInRoot.toString())
                    .put("disabled", n.config.getOrNull(SemanticsProperties.Disabled) != null)
                    .put("selected", n.config.getOrNull(SemanticsProperties.ContentDescription)
                        .orEmpty().any { it.endsWith(", selected") }))
            }
        }
        runCatching {
            data.put("aKey", nodes(hasContentDescription("a, row 2,", substring = true)))
            data.put("editAction", nodes(hasContentDescription("Edit key", substring = true)))
            data.put("selectedKeys", nodes(hasContentDescription(", selected", substring = true)))
            inst.runOnMainSync {
                val activities = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                val activity = activities.firstOrNull { it is MainActivity }
                data.put("mainResumed", activity != null)
                activity?.window?.decorView?.let { view ->
                    data.put("windowFocused", view.hasWindowFocus()).put("width", view.width).put("height", view.height)
                    data.put("imeVisible", androidx.core.view.ViewCompat.getRootWindowInsets(view)
                        ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()))
                }
            }
        }.onFailure { data.put("captureFailureType", it.javaClass.simpleName) }
        val file = File(ctx.filesDir, "tour/editor-timeout-${SystemClock.uptimeMillis()}.json")
        file.parentFile!!.mkdirs()
        file.writeText(data.toString(2))
    }

    private fun waitFor(what: String, timeoutMs: Long = 20000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (runCatching(cond).getOrDefault(false)) return; SystemClock.sleep(150)
            // Let the app's own timers run (auto-save waits 700 ms): the test clock moves only when told to.
            runCatching { compose.mainClock.advanceTimeBy(150) } }
        if (what == "[Edit key]") runCatching { captureEditTimeout() }
        val screen = runCatching { compose.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes().take(60)
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString() }.joinToString(" | ") }.getOrNull()
        throw AssertionError("Timed out waiting for $what. Screen: $screen")
    }
    private fun exists(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun editableLabel() = hasSetTextAction() and hasText("Label", substring = true)
    private fun hasEditableLabel() = compose.onAllNodes(editableLabel()).fetchSemanticsNodes().isNotEmpty()
    /** A control shown as a symbol, found by its spoken name. */
    private fun seeDesc(desc: String, timeoutMs: Long = 20000) = waitFor("[$desc] on screen", timeoutMs) { exists(hasContentDescription(desc, substring = true)) }
    private fun see(text: String, timeoutMs: Long = 20000) = waitFor("'$text'", timeoutMs) { exists(hasText(text, substring = true)) }
    private fun click(text: String, inDialog: Boolean = false) {
        val scope = if (inDialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog())
        val m = (hasText(text) and hasClickAction() and scope) or (hasClickAction() and hasAnyDescendant(hasText(text)) and scope)
        waitFor("'$text' to click") { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(m).onFirst().also { runCatching { it.performScrollTo() } }.performClick(); compose.waitForIdle()
    }
    private fun clickDesc(desc: String, inDialog: Boolean = false) {
        val scope = if (inDialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog())
        val m = hasContentDescription(desc, substring = true) and hasClickAction() and isEnabled() and scope
        waitFor("[$desc]") { exists(m) }
        compose.onAllNodes(m, useUnmergedTree = true).onFirst().also { runCatching { it.performScrollTo() } }.performClick(); compose.waitForIdle()
    }
    private fun menu(desc: String, item: String) {
        clickDesc(desc)
        val m = hasClickAction() and (hasText(item) or hasAnyDescendant(hasText(item)))
        waitFor("menu '$item'") { compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(m, useUnmergedTree = true).onLast().performClick(); compose.waitForIdle()
    }
    private fun type(label: String, text: String, inDialog: Boolean = false) {
        val m = hasSetTextAction() and hasText(label, substring = true) and (if (inDialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog()))
        waitFor("field '$label'") { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(m).onFirst().performTextReplacement(text); compose.waitForIdle()
    }
    private fun back() {
        val m = hasContentDescription("Back to ", substring = true) and hasClickAction() and !hasAnyAncestor(isDialog())
        waitFor("a back row") { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(m).onFirst().performClick(); compose.waitForIdle()
    }
    private fun ensureGridNodeVisible(matcher: SemanticsMatcher) {
        if (exists(matcher)) return
        while (!exists(matcher) && exists(hasContentDescription("Next columns") and hasClickAction() and isEnabled())) {
            clickDesc("Next columns")
        }
        if (exists(matcher)) return
        while (!exists(matcher) && exists(hasContentDescription("Previous columns") and hasClickAction() and isEnabled())) {
            clickDesc("Previous columns")
        }
    }

    private fun ws() = repo.config.draft().workspace!!

    /** Physical screen/IME bounds, independent of Compose's semantic-click reachability. */
    private fun dialogActionsStayAboveTheKeyboard(vararg actions: String) {
        val ui = inst.uiAutomation
        val imeBounds = android.graphics.Rect()
        waitFor("the actual keyboard's visible native input root") {
            inst.runOnMainSync {
                imeBounds.setEmpty()
                val service = TestHooks.ime()
                val input = service?.let { TestHooks.keyboardView(it) }?.parent as? android.view.View
                if (service?.isInputViewShown == true && input?.isShown == true && input.width > 0 && input.height > 0) {
                    val position = IntArray(2); input.getLocationOnScreen(position)
                    imeBounds.set(position[0], position[1], position[0] + input.width, position[1] + input.height)
                }
            }
            imeBounds.height() > 0 && imeBounds.top > 0
        }
        assertEquals("dev.mollikey.app/.ime.MolliKeyImeService", android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD))
        val screenshot = ui.takeScreenshot() ?: error("No physical screenshot")
        actions.forEach { action ->
            val control = compose.onNode(hasText(action) and hasClickAction() and hasAnyAncestor(isDialog()))
            val node = control.fetchSemanticsNode()
            // Unclipped physical coordinates include the dialog window's pan/offset; root-relative visibility alone does not.
            val position = node.positionOnScreen
            assertTrue("$action must be visible above the keyboard; position=$position, size=${node.size}, ime=$imeBounds",
                node.size.width > 0 && node.size.height > 0 && position.x >= 0 && position.x + node.size.width <= screenshot.width &&
                    position.y >= 0 && position.y + node.size.height <= imeBounds.top)
            control.assertIsDisplayed()
        }
    }

    @Test fun variantTextEditingAndResetKeepOtherPresentationFieldsAndHistory() {
        val base = dev.mollikey.core.templates.Templates.workspace()
        val fixtureKey = Button("symbol-fixture-key", presentation = Presentation(text = "base", contentDescription = "Base key"),
            bindings = listOf(Binding(Trigger.TAP, "symbol-fixture-tap")), stateVariants = listOf(StateVariant(
                StateCondition("symbol-mode", "on"), presentation = Presentation(text = "Variant face", imageAssetId = "img-water",
                    contentDescription = "Variant description", symbol = "copy"))))
        val fixture = base.copy(
            states = base.states + StateDef("symbol-mode", listOf("off", "on"), "off"),
            effects = base.effects + Effect.CommitText("symbol-fixture-tap", "x"), buttons = base.buttons + fixtureKey,
            layouts = base.layouts + Layout("symbol-fixture-grid", 1, 1),
            groups = base.groups + Group("symbol-fixture-group", "Fixture keys", "symbol-fixture-grid", listOf(Placement(fixtureKey.id, 0, 0))),
            keyboards = base.keyboards + Keyboard("symbol-fixture", "Symbol fixture", listOf("symbol-fixture-group"), stateIds = listOf("symbol-mode")),
        )
        val checked = repo.config.saveDraftJson(Codec.encode(fixture)) as dev.mollikey.core.config.CheckResult.Checked
        assertTrue(checked.report.errors.isEmpty())
        fun presentation() = ws().buttons.single { it.id == fixtureKey.id }.stateVariants.single().presentation!!
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Symbol fixture"); click("Fixture keys")
        clickDesc("Base key, row 1"); clickDesc("Edit key")
        click("More settings")
        clickDesc("Text when symbol-mode = on")
        type("Text (empty = inherited)", "Changed variant", inDialog = true)
        type("Spoken (empty = inherited)", "Updated variant voice", inDialog = true)
        click("Save", inDialog = true)
        waitFor("the variant words are saved") { presentation().text == "Changed variant" }
        assertEquals("copy", presentation().symbol)
        assertEquals("img-water", presentation().imageAssetId)
        assertEquals("Updated variant voice", presentation().contentDescription)
        clickDesc("Reset text")
        waitFor("only the variant text is reset") { presentation().text == null }
        assertEquals("copy", presentation().symbol)
        assertEquals("img-water", presentation().imageAssetId)
        assertEquals("Updated variant voice", presentation().contentDescription)
        clickDesc("Undo"); waitFor("Undo restores the edited text") { presentation().text == "Changed variant" }
        assertEquals("copy", presentation().symbol)
        clickDesc("Redo"); waitFor("Redo restores the text reset") { presentation().text == null }
        assertEquals("img-water", presentation().imageAssetId)
        assertEquals("Updated variant voice", presentation().contentDescription)
        keyboardHasTheChanges()
    }
    @Test fun variantConditionsCanBeCreatedAndEditedTogetherWithoutLosingPayload() {
        val base = dev.mollikey.core.templates.Templates.workspace()
        val original = StateVariant(StateCondition("mode", "on"), listOf(StateCondition("tone", "quiet")),
            presentation = Presentation(text = "Conditional", imageAssetId = "img-water", contentDescription = "Conditional voice", symbol = "copy"),
            bindings = listOf(Binding(Trigger.TAP, "condition-tap"), Binding(Trigger.SWIPE_UP, "condition-swipe")),
            styleOverride = StyleProperties(cornerRadiusDp = 8f))
        val key = Button("condition-key", presentation = Presentation(text = "base", contentDescription = "Base conditional key"),
            bindings = listOf(Binding(Trigger.TAP, "condition-base")), stateVariants = listOf(original))
        val fixture = base.copy(
            states = base.states + listOf(StateDef("mode", listOf("off", "on"), "off"), StateDef("tone", listOf("quiet", "loud"), "quiet")),
            effects = base.effects + listOf(Effect.CommitText("condition-base", "x"), Effect.CommitText("condition-tap", "v"), Effect.CommitText("condition-swipe", "s")),
            buttons = base.buttons + key, layouts = base.layouts + Layout("condition-grid", 1, 1),
            groups = base.groups + Group("condition-group", "Conditional keys", "condition-grid", listOf(Placement(key.id, 0, 0))),
            keyboards = base.keyboards + Keyboard("condition-board", "Conditions board", listOf("condition-group"), stateIds = listOf("mode", "tone")),
        )
        val checked = repo.config.saveDraftJson(Codec.encode(fixture)) as dev.mollikey.core.config.CheckResult.Checked
        assertTrue(checked.report.errors.isEmpty())
        fun variants() = ws().buttons.single { it.id == key.id }.stateVariants
        fun choose(description: String) {
            val m = hasContentDescription(description) and hasClickAction() and hasAnyAncestor(isDialog())
            compose.onNode(m).performScrollTo().performClick(); compose.waitForIdle()
        }
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Conditions board"); click("Conditional keys")
        clickDesc("Base conditional key, row 1"); clickDesc("Edit key"); click("More settings")
        val before = repo.config.draftJson()
        clickDesc("Conditions when mode = on and tone = quiet")
        choose("mode: any value"); choose("tone: any value")
        compose.onNode(hasText("Save") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsNotEnabled()
        click("Cancel", inDialog = true)
        assertEquals("Cancel never writes the temporary conditions", before, repo.config.draftJson())
        clickDesc("Conditions when mode = on and tone = quiet")
        choose("tone = loud")
        // The original mode selection must survive changing another state.
        compose.onNode(hasContentDescription("mode = on") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsSelected()
        click("Save", inDialog = true)
        val changed = original.copy(andWhen = listOf(StateCondition("tone", "loud")))
        waitFor("the new conjunction is saved") { variants() == listOf(changed) }
        clickDesc("Undo"); waitFor("one Undo restores conditions and payload") { variants() == listOf(original) }
        clickDesc("Redo"); waitFor("one Redo restores conditions and payload") { variants() == listOf(changed) }
        clickDesc("Show something else in a state")
        choose("mode = off"); choose("tone = loud")
        type("What it shows then", "Second face", inDialog = true)
        compose.waitForIdle()
        val shot = inst.uiAutomation.takeScreenshot()
        if (shot != null) File(ctx.filesDir, "tour/conditional-authoring-dialog.png").also { it.parentFile!!.mkdirs() }.outputStream().use {
            shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        dialogActionsStayAboveTheKeyboard("Add", "Cancel")
        compose.onNode(hasText("Add") and hasClickAction() and hasAnyAncestor(isDialog())).performTouchInput { click() }
        compose.waitForIdle()
        waitFor("a second conjunction is created") { variants().size == 2 }
        assertEquals(changed, variants().first())
        assertEquals(setOf(StateCondition("mode", "off"), StateCondition("tone", "loud")), variants().last().conditions.toSet())
        assertEquals(Presentation(text = "Second face"), variants().last().presentation)
        assertEquals(null, variants().last().bindings); assertEquals(null, variants().last().styleOverride)
        clickDesc("Undo"); waitFor("one Undo removes only the new conjunction") { variants() == listOf(changed) }
        clickDesc("Redo"); waitFor("one Redo recreates the conjunction") { variants().size == 2 }
        keyboardHasTheChanges()

        val beforeDuplicate = repo.config.draftJson()
        val undoBeforeDuplicate = repo.config.undoLabel()
        clickDesc("Show something else in a state")
        choose("mode = on"); choose("tone = loud")
        type("What it shows then", "Conflicting duplicate", inDialog = true)
        dialogActionsStayAboveTheKeyboard("Add", "Cancel")
        compose.onNode(hasText("Add") and hasClickAction() and hasAnyAncestor(isDialog())).performTouchInput { click() }
        see("Not changed:")
        assertEquals("Add must not upsert a matching row or erase its media", beforeDuplicate, repo.config.draftJson())
        assertEquals("Rejected creation adds no history step", undoBeforeDuplicate, repo.config.undoLabel())

        // D35 also permits separate, agreeing payload fragments with the same conjunction.
        // Select the later row explicitly: matching conditions alone would edit the first one.
        // Seed only after disposing the live editor, then reopen its normal startup path to load the new fixture.
        main?.close(); main = null
        val other = variants().last()
        val fragment = StateVariant(changed.condition, changed.andWhen, styleOverride = changed.styleOverride)
        assertTrue(repo.config.edit { w -> w.copy(buttons = w.buttons.map { b ->
            if (b.id == key.id) b.copy(stateVariants = b.stateVariants + fragment) else b
        }) } is dev.mollikey.core.config.EditResult.Applied)
        waitFor("a separate payload fragment is added") { variants() == listOf(changed, other, fragment) }
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Conditions board"); click("Conditional keys")
        clickDesc("Base conditional key, row 1"); clickDesc("Edit key"); click("More settings")
        clickDesc("Conditions when mode = on and tone = loud, variant 3")
        choose("tone = quiet"); click("Save", inDialog = true)
        val movedFragment = fragment.copy(andWhen = listOf(StateCondition("tone", "quiet")))
        waitFor("only the selected later fragment changes") { variants() == listOf(changed, other, movedFragment) }
        clickDesc("Undo"); waitFor("Undo restores only the fragment conditions") { variants() == listOf(changed, other, fragment) }
        clickDesc("Redo"); waitFor("Redo retains the first row and moves only the selected fragment") { variants() == listOf(changed, other, movedFragment) }
        keyboardHasTheChanges()
    }

    @Test fun editingConditionsRefusesConflictingSymbolsAndKeepsThePublishedKeyboard() {
        val base = dev.mollikey.core.templates.Templates.workspace()
        val key = Button("symbol-key", presentation = Presentation(text = "Symbol sample"),
            bindings = listOf(Binding(Trigger.TAP, "symbol-tap")), stateVariants = listOf(
                StateVariant(StateCondition("mode", "on"), listOf(StateCondition("tone", "quiet")), presentation = Presentation(symbol = "copy")),
                StateVariant(StateCondition("mode", "off"), presentation = Presentation(symbol = "cut")),
            ))
        val fixture = base.copy(
            states = base.states + listOf(StateDef("mode", listOf("off", "on"), "off"), StateDef("tone", listOf("quiet", "loud"), "quiet")),
            effects = base.effects + Effect.CommitText("symbol-tap", "x"),
            buttons = base.buttons + key, layouts = base.layouts + Layout("symbol-grid", 1, 1),
            groups = base.groups + Group("symbol-group", "Symbol keys", "symbol-grid", listOf(Placement(key.id, 0, 0))),
            keyboards = base.keyboards + Keyboard("symbol-board", "Symbol board", listOf("symbol-group"), stateIds = listOf("mode", "tone")),
        )
        val config = repo.config
        val checked = config.saveDraftJson(Codec.encode(fixture)) as dev.mollikey.core.config.CheckResult.Checked
        assertTrue(checked.report.errors.isEmpty())
        assertTrue(config.activate() is dev.mollikey.core.config.ActivateResult.Activated)
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Symbol board"); click("Symbol keys")
        clickDesc("Symbol sample, row 1"); clickDesc("Edit key"); click("More settings")
        val before = config.draftJson(); val undo = config.undoLabel(); val active = config.active()

        clickDesc("Conditions when mode = off")
        val option = hasContentDescription("mode = on") and hasClickAction() and hasAnyAncestor(isDialog())
        compose.onNode(option).performScrollTo().performClick()
        compose.onNode(hasText("Save") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsDisplayed().performTouchInput { click() }
        see("sets different symbols")
        assertEquals(before, config.draftJson())
        assertEquals(undo, config.undoLabel())
        assertEquals(active, config.active())
    }

    private fun arabicMapKey(id: String): SemanticsNodeInteraction {
        val spoken = ws().buttons.single { it.id == id }.presentation.spokenLabel!!
        return compose.onNode(SemanticsMatcher("Arabic map key $id") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith("$spoken, row ") }
        })
    }
    /** The keyboard has every saved change, without any Apply step. */
    private fun keyboardHasTheChanges() = waitFor("the keyboard to have the changes", 30000) { repo.config.active().bundle == repo.config.draft().bundle }

    private fun seedAlignmentBoard() {
        val added = repo.config.edit { w ->
            w.copy(layouts = w.layouts + dev.mollikey.core.model.Layout("alignment-grid", 2, 10),
                groups = w.groups + dev.mollikey.core.model.Group("alignment-group", "Centred letters", "alignment-grid",
                    ('a'..'i').mapIndexed { i, c -> dev.mollikey.core.model.Placement("key-$c", 0, i) }),
                keyboards = w.keyboards + dev.mollikey.core.model.Keyboard("alignment-board", "Row test", listOf("alignment-group"), stateIds = w.states.map { it.id }))
        }
        assertTrue(added.toString(), added is dev.mollikey.core.config.EditResult.Applied)
    }

    @Test fun ownershipCopiesAndRefinementKeepRetainedRowPositions() {
        val base = ws()
        val seeded = base.copy(
            layouts = base.layouts + dev.mollikey.core.model.Layout("ownership-grid", 2, 10),
            groups = base.groups + listOf(
                dev.mollikey.core.model.Group("actor-row", "Actor row", "ownership-grid", listOf(
                    dev.mollikey.core.model.Placement("key-a", 0, 0), dev.mollikey.core.model.Placement("key-b", 0, 3))),
                dev.mollikey.core.model.Group("retained-row", "Retained row", "ownership-grid", listOf(
                    dev.mollikey.core.model.Placement("key-c", 1, 1, columnSpan = 3)),
                    rowAlignments = mapOf(1 to dev.mollikey.core.model.RowAlignment.RIGHT))),
            keyboards = base.keyboards + dev.mollikey.core.model.Keyboard("ownership-board", "Ownership test",
                listOf("actor-row", "retained-row"), stateIds = base.states.map { it.id }),
        )
        val checked = repo.config.saveDraftJson(dev.mollikey.core.model.Codec.encode(seeded)) as dev.mollikey.core.config.CheckResult.Checked
        assertTrue(checked.report.errors.isEmpty())
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Ownership test"); click("Retained row")
        fun key() = compose.onNode(hasContentDescription("c, row 2,", substring = true))
        val before = repo.config.draftJson()
        val original = key().fetchSemanticsNode().boundsInRoot
        assertEquals(1, ws().groups.single { it.id == "retained-row" }.placements.single().column)
        clickDesc("c, row 2,"); clickDesc("Edit key"); see("Only this group"); click("Only this group")
        waitFor("the isolated key is editable") { hasEditableLabel() }
        back(); key().performScrollTo()
        waitFor("key-only scope copy stays put") { kotlin.math.abs(key().fetchSemanticsNode().boundsInRoot.left - original.left) <= 1f }
        assertEquals(1, ws().groups.single { it.id == "retained-row" }.placements.single().column)
        clickDesc("Undo"); waitFor("scope copy Undo restores the original") { repo.config.draftJson() == before }

        click("More settings"); clickDesc("Make this grid its own")
        waitFor("the grid is independently owned") { ws().groups.single { it.id == "retained-row" }.layoutId != "ownership-grid" }
        see("Own"); key().performScrollTo()
        waitFor("grid ownership copy stays put") { kotlin.math.abs(key().fetchSemanticsNode().boundsInRoot.left - original.left) <= 1f }
        clickDesc("Undo"); waitFor("grid copy Undo restores sharing") { repo.config.draftJson() == before }
        back(); click("Actor row"); clickDesc("a, row 1,"); menu("Key options", "Move or resize"); clickDesc("Wider")
        waitFor("the actor refines its shared grid") { ws().layouts.single { it.id == "ownership-grid" }.columnScale == 2 }
        keyboardHasTheChanges()
        back(); click("Retained row"); seeDesc("Grid of 2 rows and 20 columns"); key().performScrollTo()
        waitFor("the unrelated retained row has the same physical bounds") {
            val now = key().fetchSemanticsNode().boundsInRoot
            kotlin.math.abs(now.left - original.left) <= 1f && kotlin.math.abs(now.width - original.width) <= 1f
        }
        assertEquals(2, ws().groups.single { it.id == "retained-row" }.placements.single().column)
        assertEquals(mapOf(1 to dev.mollikey.core.model.RowAlignment.RIGHT), ws().groups.single { it.id == "retained-row" }.rowAlignments)
        clickDesc("Undo"); waitFor("one Undo restores the whole shared lattice") { repo.config.draftJson() == before }
    }

    @Test fun aCoarseGridGetsHalfWidthsWithoutManualRefinementAndUndoRestoresIt() {
        seedAlignmentBoard()
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Row test"); click("Centred letters")
        ensureGridNodeVisible(hasContentDescription("i, row 1,", substring = true))
        fun key() = compose.onNode(hasContentDescription("i, row 1,", substring = true))
        val bounds = key().fetchSemanticsNode().boundsInRoot
        val pitch = bounds.left - compose.onNode(hasContentDescription("h, row 1,", substring = true)).fetchSemanticsNode().boundsInRoot.left
        clickDesc("i, row 1,"); menu("Key options", "Move or resize"); see("Width: 2 (the usual)")
        val before = repo.config.draftJson()
        clickDesc("Wider")
        waitFor("a half-width edit refines and resizes atomically") {
            ws().layouts.single { it.id == "alignment-grid" }.columnScale == 2 &&
                ws().groups.single { it.id == "alignment-group" }.placements.single { it.buttonId == "key-i" }.columnSpan == 3
        }
        see("Width: 3 · usual key: 2")
        ensureGridNodeVisible(hasContentDescription("i, row 1,", substring = true))
        waitFor("one and a half keys rendered") {
            val shown = key().fetchSemanticsNode().boundsInRoot
            kotlin.math.abs(shown.left - bounds.left) <= 1f && kotlin.math.abs((shown.width - bounds.width) / pitch - 0.5f) < 0.06f
        }
        keyboardHasTheChanges()
        val proof = File(ctx.filesDir, "tour/15-half-width.png").also { it.parentFile!!.mkdirs() }
        inst.uiAutomation.takeScreenshot()?.let { bitmap -> try {
            proof.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() } }
        val widened = repo.config.draftJson()
        clickDesc("Undo"); waitFor("one Undo restores the original coarse lattice") { repo.config.draftJson() == before }
        clickDesc("Redo"); waitFor("Redo restores half width") { repo.config.draftJson() == widened }
        ensureGridNodeVisible(hasContentDescription("i, row 1,", substring = true))
        waitFor("redone width renders") { kotlin.math.abs((key().fetchSemanticsNode().boundsInRoot.width - bounds.width) / pitch - 0.5f) < 0.06f }
        // History may briefly remove this occurrence's selection while coordinates change;
        // the on-demand movement panel is not configuration/history state. Open it again.
        if (!exists(hasContentDescription("Narrower"))) menu("Key options", "Move or resize")
        clickDesc("Narrower"); waitFor("back to ordinary width") {
            ws().groups.single { it.id == "alignment-group" }.placements.single { it.buttonId == "key-i" }.columnSpan == 2
        }
        waitFor("ordinary width and its minimum render") {
            kotlin.math.abs(key().fetchSemanticsNode().boundsInRoot.width - bounds.width) <= 1f &&
                compose.onNode(hasContentDescription("Narrower") and hasClickAction()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) != null
        }
        val ordinary = repo.config.draftJson()
        key().performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width - 3f, height - 3f))
            moveBy(androidx.compose.ui.geometry.Offset(width / 2f, 0f), delayMillis = 100)
        }
        assertTrue("the resize handle actually previews growth", key().fetchSemanticsNode().boundsInRoot.width > bounds.width + 1f)
        assertEquals("preview has not saved", ordinary, repo.config.draftJson())
        key().performTouchInput { cancel() }
        assertEquals("cancelled half-step drag does not save", ordinary, repo.config.draftJson())
        assertTrue(kotlin.math.abs(key().fetchSemanticsNode().boundsInRoot.width - bounds.width) <= 1f)
    }

    @Test fun aSharedWidthReferenceNamesItsUsersAndJoinsOldHalfSlotsForBothKindsOfKey() {
        assertTrue(repo.config.edit { w -> w.copy(
            layouts = w.layouts + dev.mollikey.core.model.Layout("old-half-grid", 1, 10),
            groups = w.groups + dev.mollikey.core.model.Group("old-half-group", "Old half grid", "old-half-grid", listOf(
                dev.mollikey.core.model.Placement("key-a", 0, 0, columnSpan = 2),
                dev.mollikey.core.model.Placement("key-b", 0, 4, columnSpan = 6))),
            keyboards = w.keyboards + listOf(
                dev.mollikey.core.model.Keyboard("old-board", "Old grid board", listOf("old-half-group"), stateIds = w.states.map { it.id }),
                dev.mollikey.core.model.Keyboard("other-old-board", "Other grid board", listOf("old-half-group"), stateIds = w.states.map { it.id })))
        } is dev.mollikey.core.config.EditResult.Applied)
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Old grid board"); click("Old half grid"); clickDesc("a, row 1,")
        val before = repo.config.draftJson()
        menu("Key options", "New key width"); see("Other grid board")
        val scopeProof = File(ctx.filesDir, "tour/16-new-key-width.png").also { it.parentFile!!.mkdirs() }
        inst.uiAutomation.takeScreenshot()?.let { bitmap -> try {
            scopeProof.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() } }
        click("Cancel", inDialog = true)
        assertEquals(before, repo.config.draftJson())
        menu("Key options", "New key width"); see("Other grid board"); click("Use this width", inDialog = true)
        waitFor("shared reference saved") { ws().layouts.single { it.id == "old-half-grid" }.keyWidthUnit == 2 }
        val referenced = repo.config.draftJson()
        val slot = compose.onNode(hasContentDescription("Empty: add a key at row 1, column 3"))
        waitFor("joined target renders at ordinary width") {
            kotlin.math.abs(slot.fetchSemanticsNode().boundsInRoot.width -
                compose.onNode(hasContentDescription("a, row 1,", substring = true)).fetchSemanticsNode().boundsInRoot.width) <= 1f &&
                !exists(hasContentDescription("Empty: add a key at row 1, column 4"))
        }
        clickDesc("Empty: add a key at row 1, column 3"); type("Find", "z", inDialog = true); click("Built-in (1)", inDialog = true)
        val result = (hasText("z") or hasAnyDescendant(hasText("z"))) and hasClickAction() and !hasSetTextAction() and hasAnyAncestor(isDialog())
        compose.onAllNodes(result).onFirst().performScrollTo().performClick(); compose.waitForIdle()
        waitFor("existing key uses the whole joined slot") { ws().groups.single { it.id == "old-half-group" }.placements.any {
            it.buttonId == "key-z" && it.column == 2 && it.columnSpan == 2 } }
        clickDesc("Undo"); waitFor("one Undo removes the insertion") { repo.config.draftJson() == referenced }
        clickDesc("Empty: add a key at row 1, column 3"); click("New key", inDialog = true)
        type("Label", "Joined"); type("Text", "joined"); click("Create")
        waitFor("new key uses the whole joined slot") { ws().groups.single { it.id == "old-half-group" }.placements.any {
            it.column == 2 && it.columnSpan == 2 && ws().buttons.single { b -> b.id == it.buttonId }.presentation.text == "Joined" } }
        keyboardHasTheChanges()
        clickDesc("Undo"); waitFor("one Undo removes the created key and placement") { repo.config.draftJson() == referenced }
        // The alternate Key/Library route must use the same full width; it used to default to one raw cell.
        clickDesc("a, row 1, column 1"); clickDesc("Edit key"); see("Everywhere"); click("Everywhere")
        waitFor("shared key fields are editable") { hasEditableLabel() }
        click("More settings"); clickDesc("Put it in a group"); click("Old half grid", inDialog = true)
        waitFor("the alternate insertion uses the full width") { ws().groups.single { it.id == "old-half-group" }.placements.any {
            it.buttonId == "key-a" && it.column == 2 && it.columnSpan == 2 } }
        keyboardHasTheChanges()
        clickDesc("Undo"); waitFor("one Undo restores the alternate insertion") { repo.config.draftJson() == referenced }
        click("Keyboards"); click("Old grid board"); click("Old half grid")
        clickDesc("Undo"); waitFor("one Undo restores the prior width reference") { repo.config.draftJson() == before }
    }

    @Test fun mixedRowAlignmentNeedsAnExplicitChoiceAndCancelKeepsIt() {
        seedAlignmentBoard()
        assertTrue(repo.config.setRowAlignment("alignment-group", setOf(0), dev.mollikey.core.model.RowAlignment.CENTRE) is dev.mollikey.core.config.EditResult.Applied)
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Row test"); click("Centred letters")
        val before = repo.config.draftJson()
        menu("Group options", "Align rows"); see("Mixed")
        compose.onNode(hasText("Save") and hasAnyAncestor(isDialog())).assertIsNotEnabled()
        compose.onNode(hasText("Free") and hasAnyAncestor(isDialog())).assertIsNotSelected()
        click("Cancel", inDialog = true)
        assertEquals(before, repo.config.draftJson())
    }

    @Test fun rowAlignmentIsChosenAfterEditingAndUndoRestoresTheWholeGrid() {
        seedAlignmentBoard()
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000); click("Row test"); click("Centred letters")
        fun letter(c: Char) = compose.onNode(hasContentDescription("$c, row 1,", substring = true))
        ensureGridNodeVisible(hasContentDescription("a, row 1,", substring = true))
        val first = letter('a').fetchSemanticsNode().boundsInRoot
        ensureGridNodeVisible(hasContentDescription("Empty: add a key at row 1, column 10"))
        val edge = compose.onNode(hasContentDescription("Empty: add a key at row 1, column 10")).fetchSemanticsNode().boundsInRoot.right
        val before = repo.config.draftJson()
        menu("Group options", "Align rows"); click("Centre", inDialog = true); click("Cancel", inDialog = true)
        assertEquals("choosing then cancelling never saves", before, repo.config.draftJson())
        menu("Group options", "Align rows"); click("Centre", inDialog = true); click("Save", inDialog = true)
        waitFor("exact centre and policy saved together") {
            val w = ws(); w.layouts.single { it.id == "alignment-grid" }.columns == 20 &&
                w.groups.single { it.id == "alignment-group" }.rowAlignments.values.toSet() == setOf(dev.mollikey.core.model.RowAlignment.CENTRE)
        }
        var observed = "not sampled"
        try {
            ensureGridNodeVisible(hasContentDescription("a, row 1,", substring = true))
            waitFor("exact centre rendered on left") {
                val a = letter('a').fetchSemanticsNode().boundsInRoot
                a.left > first.left + 1f && kotlin.math.abs(a.width - first.width) <= 1f
            }
            val a = letter('a').fetchSemanticsNode().boundsInRoot
            ensureGridNodeVisible(hasContentDescription("i, row 1,", substring = true))
            waitFor("exact centre rendered on right") {
                val i = letter('i').fetchSemanticsNode().boundsInRoot
                observed = "before=$first mapRight=$edge afterFirst=$a afterLast=$i leftGap=${a.left - first.left} rightGap=${edge - i.right} widthDelta=${a.width - first.width}"
                // Independent integer-pixel rounding of the two edges can leave exactly one pixel of imbalance.
                kotlin.math.abs((a.left - first.left) - (edge - i.right)) <= 1f
            }
        } catch (failure: AssertionError) {
            throw AssertionError("Rendered alignment: $observed", failure)
        } finally {
            val proof = File(ctx.filesDir, "tour/14-row-alignment.png").also { it.parentFile!!.mkdirs() }
            val bitmap = inst.uiAutomation.takeScreenshot()
            if (bitmap != null) try { proof.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } finally { bitmap.recycle() }
            File(ctx.filesDir, "tour/14-row-bounds.txt").writeText(observed)
        }
        val aligned = repo.config.draftJson()
        keyboardHasTheChanges()
        clickDesc("Undo"); waitFor("one Undo restores geometry, scale and policy") { repo.config.draftJson() == before }
        ensureGridNodeVisible(hasContentDescription("a, row 1,", substring = true))
        waitFor("original width renders after Undo") { kotlin.math.abs(letter('a').fetchSemanticsNode().boundsInRoot.left - first.left) < 1f }
        clickDesc("Redo"); waitFor("Redo restores exact centre") { repo.config.draftJson() == aligned }
        keyboardHasTheChanges()
    }

    /**
     * D48: phone services are chosen on their own page, by capability. A provider that sends text outside MolliKey asks
     * first and names who gets it; choosing it leaves the other capabilities' choices alone; the choice stays with the
     * phone and never goes into an exported keyboard.
     */
    @Test fun phoneServicesAreChosenOnTheirOwnPageAndNeverExported() {
        repo.bridgeSettings = null
        try {
            main = ActivityScenario.launch(MainActivity::class.java)
            see("Your keyboards", timeoutMs = 90000)
            click("Phone services")
            see("Completion"); see("Spelling"); see("Next word")
            seeDesc("Who gets it: MolliKey")   // completion from your own phrases is on by default: it stays inside MolliKey
            click("Android spell checker")
            see("will send the word being typed to the spell checker")
            click("Use it", inDialog = true)
            waitFor("spelling chosen") { repo.bridgeSettings?.choices?.get(dev.mollikey.core.bridge.Capability.SPELLING) ==
                dev.mollikey.core.bridge.BridgeSettings.Choice(true, "android.spellchecker") }
            seeDesc("May send it off the phone: up to that app")
            assertEquals("completion is left as it was", dev.mollikey.core.bridge.BridgeSettings.Choice(true, "mollikey.words"),
                repo.bridgeSettings?.choices?.get(dev.mollikey.core.bridge.Capability.COMPLETION))
            // Never in an exported keyboard: no provider id anywhere in the archive.
            val archive = (repo.config.exportKeyboardArchive("english") as dev.mollikey.core.config.ArchiveExport.Exported).bytes
            val inside = StringBuilder()
            java.util.zip.ZipInputStream(archive.inputStream()).use { z -> while (true) { z.nextEntry ?: break; inside.append(z.readBytes().decodeToString()) } }
            assertTrue("no provider in the export", "spellchecker" !in inside.toString() && "mollikey.words" !in inside.toString())
            // Off again: the second "Off" row is the spelling one (completion, spelling, next word).
            compose.onAllNodes(hasText("Off") and hasClickAction(), useUnmergedTree = false)[1].performScrollTo().performClick(); compose.waitForIdle()
            waitFor("spelling off") { repo.bridgeSettings?.choices?.get(dev.mollikey.core.bridge.Capability.SPELLING)?.enabled == false }
        } finally { repo.bridgeSettings = null }
    }

    @Test fun builtInsAreChangedInPlaceRestoredAndACopyIsOptional() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)   // a cold debug build compiles the built-ins first (measured 12–14 s on the emulator)
        clickDesc("Built-in examples"); click("English")
        see("New group"); assertTrue("as shipped: nothing to restore", !exists(hasText("Built-in, changed by you")))
        // Changed in place (D57): no copy, and the keyboard says it is changed, with Restore original.
        menu("Keyboard options", "Rename"); type("Name", "English (mine)", inDialog = true); click("OK", inDialog = true)
        see("Renamed."); see("Built-in, changed by you")
        seeDesc("On the keyboard")   // D75: the top bar says the keyboard has the change, once activation is done
        assertEquals("English (mine)", ws().keyboards.single { it.id == "english" }.name)
        assertTrue(dev.mollikey.core.model.ObjectRef(dev.mollikey.core.model.Kind.KEYBOARD, "english") in repo.config.editedBuiltIns())
        keyboardHasTheChanges()
        clickDesc("Put this keyboard back as the app ships it"); see("Restored the original keyboard.")
        assertEquals("English", ws().keyboards.single { it.id == "english" }.name)
        assertTrue(!exists(hasText("Built-in, changed by you"))); assertTrue(repo.config.editedBuiltIns().isEmpty())
        // A copy is still there for whoever wants a separate one.
        menu("Keyboard options", "Copy"); type("Name", "My English", inDialog = true); click("OK", inDialog = true)
        see("Made your copy “My English”")
        val mine = ws().keyboards.single { it.name == "My English" }
        assertTrue(mine.groupIds.none { g -> g in repo.config.builtInObjects().map { it.id } })
        keyboardHasTheChanges()
    }

    /** UX review (24 October): a key in a shared group names every keyboard a change reaches, before editing. */
    @Test fun aSharedKeyNamesTheKeyboardsItChanges() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        clickDesc("Built-in examples"); click("English"); click("Latin letters")
        clickDesc("a, row 2"); clickDesc("Edit key")
        seeDesc("Changes show on")
        val said = compose.onAllNodes(hasContentDescription("Changes show on", substring = true)).fetchSemanticsNodes()
            .single().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].joinToString()
        for (k in listOf("English", "中文 拼音", "日本語 ローマ字", "Communication (AAC)")) assertTrue("$k in: $said", k in said)
        val before = repo.config.draftJson()
        click("Only this group"); waitFor("the group copy is editable") { hasEditableLabel() }
        clickDesc("Undo"); see("Only this group")
        assertEquals("group-copy Undo restores the shared key", before, repo.config.draftJson())
        assertTrue("group-copy Undo returns to scope choice", !hasEditableLabel())
        clickDesc("Redo"); waitFor("group-copy Redo restores its editable route") { hasEditableLabel() }
    }

    @Test fun localScopeIsChosenBeforeEditingAndHistoryKeepsTheCorrectOrigin() {
        repo.selectedKeyboardId = null
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        val before = ws(); val beforeBundle = repo.config.draft().bundle!!
        clickDesc("Built-in examples"); click("English"); click("Latin letters")
        clickDesc("a, row 2"); clickDesc("Edit key"); see("Only this keyboard")
        assertTrue("shared fields wait for scope", !hasEditableLabel())
        click("Only this keyboard")
        waitFor("independent key") { ws().buttons.size == before.buttons.size + 1 }
        val own = ws().buttons.single { b -> before.buttons.none { it.id == b.id } }
        type("Label", "Local a")
        waitFor("local label saved") { ws().buttons.single { it.id == own.id }.presentation.text == "Local a" }
        keyboardHasTheChanges()
        before.keyboards.filter { it.id != "english" }.forEach { k ->
            assertEquals("${k.id} unchanged", beforeBundle.keyboard(k.id), repo.config.active().bundle.keyboard(k.id))
        }
        clickDesc("Undo") // label
        waitFor("label undo") { ws().buttons.single { it.id == own.id }.presentation.text == "a" }
        waitFor("the field shows the restored label") { compose.onAllNodes(editableLabel() and hasText("a")).fetchSemanticsNodes().isNotEmpty() }
        clickDesc("Undo") // isolation
        see("Only this keyboard")
        assertTrue("undo returns to the shared scope choice", !hasEditableLabel())
        assertEquals(before.buttons, ws().buttons)
        clickDesc("Redo")
        waitFor("local route restored") { hasEditableLabel() }
        clickDesc("Redo")
        waitFor("local label restored") { ws().buttons.single { it.id == own.id }.presentation.text == "Local a" }
        back() // correct local group, not the original Latin group
        see("Local a") // the independent spoken description remains "a" until deliberately edited
        keyboardHasTheChanges()
    }

    @Test fun aSharedPopupCanBeChangedForOneKeyboardThroughItsOwnEditorRoute() {
        repo.config.edit { w -> w.copy(keyboards = w.keyboards.map { k ->
            if (k.id == "english") k.copy(groupIds = k.groupIds.map { if (it == "latin") "latin-fr" else it }) else k
        }) }
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        val before = repo.config.draft().bundle!!; val ids = ws().buttons.map { it.id }.toSet()
        clickDesc("Built-in examples"); click("Français"); click("More settings"); see("Popup groups")
        click("Keys: é · è · ê · ë")
        click("More settings"); see("Used in"); see("English, Français")
        clickDesc("Choose a key"); click("é", inDialog = true); clickDesc("Edit key")
        see("Only this keyboard"); click("Only this keyboard")
        waitFor("independent popup key") { ws().buttons.any { it.id !in ids } }
        val own = ws().buttons.single { it.id !in ids }
        type("Label", "Local accent")
        waitFor("local popup saved") { ws().buttons.single { it.id == own.id }.presentation.text == "Local accent" }
        keyboardHasTheChanges()
        assertEquals("English's shared popup unchanged", before.keyboard("english"), repo.config.active().bundle.keyboard("english"))
        back(); see("Local accent")
    }

    @Test fun theChosenKeyboardAndPrecisionSelectionDoNotChangeConfiguration() {
        repo.selectedKeyboardId = "removed-keyboard"
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        waitFor("effective chosen keyboard") { exists(hasText("Chosen keyboard")) || exists(hasText("You type with")) }
        val before = repo.config.draftJson(); val history = repo.config.undoLabel()
        click("English") // effective compiled fallback, visible even with Built-in folded
        assertEquals("opening is not selecting", "removed-keyboard", repo.selectedKeyboardId)
        click("Latin letters")
        val originalPlace = ws().groups.single { it.id == "latin" }.placements.first { it.buttonId == "key-a" }
        clickDesc("Choose a key")
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("a"))
        click("a", inDialog = true)
        seeDesc("Edit key")
        assertEquals("selection does not rewrite the board", before, repo.config.draftJson())
        assertEquals(history, repo.config.undoLabel())
        val target = compose.onNode(hasContentDescription("a, row 2", substring = true))
        val bounds = target.fetchSemanticsNode().boundsInRoot
        target.performTouchInput {
            down(androidx.compose.ui.geometry.Offset(bounds.width * 0.25f, bounds.height * 0.25f))
            moveBy(androidx.compose.ui.geometry.Offset(bounds.width * 1.2f, 0f)); cancel()
        }
        assertEquals("cancelled drag does not save", before, repo.config.draftJson())
        assertTrue("gesture alternatives are on demand", !exists(hasContentDescription("Move left") and hasClickAction()))
        menu("Key options", "Move or resize")
        seeDesc("Move left"); clickDesc("Move right")
        waitFor("moved placement") { ws().groups.single { it.id == "latin" }.placements.first { it.buttonId == "key-a" }.column != originalPlace.column }
        clickDesc("Undo"); waitFor("one Undo restores the arrangement") { repo.config.draftJson() == before }
        menu("Key options", "Swap"); clickDesc("Choose a key")
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("s"))
        click("s", inDialog = true)
        waitFor("the large selection route performs Swap") { ws().groups.single { it.id == "latin" }.placements.first { it.buttonId == "key-a" }.column == 3 }
        clickDesc("Undo"); waitFor("one Undo restores the picker swap") { repo.config.draftJson() == before }
        clickDesc("Choose a key"); click("Close", inDialog = true)
        assertEquals("picker cancel is not an edit", before, repo.config.draftJson())
        back(); back(); click("Settings"); see("Default: 4 dp across · 6 dp down")
        assertEquals("viewing comfort defaults does not write", before, repo.config.draftJson())
        clickDesc("Set both directions to 4 dp")
        waitFor("a deliberate equal spacing override") { ws().app.keySpacingDp == 4f }
        see("4 dp both directions"); keyboardHasTheChanges()
        clickDesc("Undo"); waitFor("one Undo restores directional defaults") { repo.config.draftJson() == before }
        see("Default: 4 dp across · 6 dp down")
    }

    @Test fun aPhysicalRightDragMovesAnArabicKeyRightAndUndoRestoresItsRow() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        clickDesc("Built-in examples"); click("العربية"); click("Arabic")
        val before = repo.config.draftJson()
        val original = ws().groups.single { it.id == "arabic" }.placements.first { it.row == 0 && it.column == 2 }
        val target = compose.onNode(hasContentDescription(", row 1, column 3", substring = true))
        val bounds = target.fetchSemanticsNode().boundsInRoot
        val first = ws().groups.single { it.id == "arabic" }.placements.first { it.row == 0 && it.column == 0 }
        assertTrue("the RTL map begins at the physical right edge",
            arabicMapKey(first.buttonId).fetchSemanticsNode().boundsInRoot.left > bounds.left)
        target.performTouchInput {
            down(androidx.compose.ui.geometry.Offset(bounds.width * 0.25f, bounds.height * 0.25f))
            moveBy(androidx.compose.ui.geometry.Offset(bounds.width * 1.1f, 0f), delayMillis = 80); up()
        }
        waitFor("Arabic key moved physically right") {
            ws().groups.single { it.id == "arabic" }.placements.first { it.buttonId == original.buttonId }.column < original.column
        }
        waitFor("the dragged key renders physically right") { arabicMapKey(original.buttonId).fetchSemanticsNode().boundsInRoot.left > bounds.left + 1f }
        clickDesc("Undo"); waitFor("Arabic arrangement restored") { repo.config.draftJson() == before }
        waitFor("the restored key returns to its screen position") { kotlin.math.abs(arabicMapKey(original.buttonId).fetchSemanticsNode().boundsInRoot.left - bounds.left) < 1f }
    }

    @Test fun arabicTapMovesFollowPhysicalDirectionAndUndoRestoresTheRow() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        clickDesc("Built-in examples"); click("العربية"); click("Arabic")
        val before = repo.config.draftJson()
        val original = ws().groups.single { it.id == "arabic" }.placements.first { it.row == 0 && it.column == 2 }
        val left = arabicMapKey(original.buttonId).fetchSemanticsNode().boundsInRoot.left
        clickDesc(", row 1, column 3"); menu("Key options", "Move or resize"); clickDesc("Move right")
        waitFor("a tap moves the Arabic key physically right") {
            ws().groups.single { it.id == "arabic" }.placements.first { it.buttonId == original.buttonId }.column < original.column
        }
        waitFor("the tapped key renders physically right") { arabicMapKey(original.buttonId).fetchSemanticsNode().boundsInRoot.left > left + 1f }
        clickDesc("Undo"); waitFor("the tap arrangement is restored") { repo.config.draftJson() == before }
    }

    @Test fun arabicNamedMovesRespectPhysicalEdgesAndDirection() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        clickDesc("Built-in examples"); click("العربية"); click("Arabic")
        val before = repo.config.draftJson()
        val original = ws().groups.single { it.id == "arabic" }.placements.first { it.row == 0 && it.column == 0 }
        val edge = compose.onNode(SemanticsMatcher("key at row 1, column 1") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any {
                Regex(", row 1, column 1(?:,|$)").containsMatchIn(it)
            }
        })
        val edgeActions = edge.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val edgeLeft = edge.fetchSemanticsNode().boundsInRoot.left
        compose.runOnIdle {
            val actions = edgeActions
            assertTrue("no rightward move beyond the physical right edge", actions.none { it.label.startsWith("Move right") })
            assertTrue("leftward move offered at the physical right edge", actions.single { it.label.startsWith("Move left") }.action())
        }
        waitFor("a named move sends the Arabic key physically left") {
            ws().groups.single { it.id == "arabic" }.placements.first { it.buttonId == original.buttonId }.column > original.column
        }
        waitFor("the named key renders physically left") { arabicMapKey(original.buttonId).fetchSemanticsNode().boundsInRoot.left < edgeLeft - 1f }
        clickDesc("Undo"); waitFor("the named arrangement is restored") { repo.config.draftJson() == before }
        val middle = ws().groups.single { it.id == "arabic" }.placements.first { it.row == 0 && it.column == 2 }
        val middleLeft = arabicMapKey(middle.buttonId).fetchSemanticsNode().boundsInRoot.left
        val middleActions = compose.onNode(hasContentDescription(", row 1, column 3", substring = true))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { assertTrue(middleActions.single { it.label.startsWith("Move right") }.action()) }
        waitFor("a named move sends the Arabic key physically right") {
            ws().groups.single { it.id == "arabic" }.placements.first { it.buttonId == middle.buttonId }.column < middle.column
        }
        waitFor("the named right move renders physically right") { arabicMapKey(middle.buttonId).fetchSemanticsNode().boundsInRoot.left > middleLeft + 1f }
        clickDesc("Undo"); waitFor("one Undo restores the named right move") { repo.config.draftJson() == before }
    }

    @Test fun arabicResizeGrowsTowardPhysicalLeftAndUndoRestoresIt() {
        val layout = (repo.config.createLayout(1, 8) as dev.mollikey.core.config.EditResult.Applied).createdId!!
        repo.config.setLayoutDirection(layout, dev.mollikey.core.model.HorizontalDirection.RTL)
        val group = (repo.config.createGroup("RTL resize", layout, "key-a") as dev.mollikey.core.config.EditResult.Applied).createdId!!
        repo.config.resizePlacement(group, 0, 0, 1, 2)
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("Library"); click("Groups"); click("RTL resize"); clickDesc("a, row 1, column 1")
        val key = compose.onNode(hasContentDescription("a, row 1, column 1", substring = true))
        val bounds = key.fetchSemanticsNode().boundsInRoot
        val before = repo.config.draftJson()
        key.performTouchInput {
            down(androidx.compose.ui.geometry.Offset(3f, height - 3f))
            moveBy(androidx.compose.ui.geometry.Offset(-bounds.width / 2f, 0f), delayMillis = 100)
        }
        val preview = key.fetchSemanticsNode().boundsInRoot
        assertTrue("RTL resize preview grows toward physical left", preview.left < bounds.left - 1f)
        assertTrue("the physical right edge stays anchored", kotlin.math.abs(preview.right - bounds.right) < 1f)
        assertEquals("a preview does not save", before, repo.config.draftJson())
        key.performTouchInput { up() }
        waitFor("RTL width saved") { ws().groups.single { it.id == group }.placements.single().columnSpan == 3 }
        // The service publishes its saved span before Authoring posts the new UI
        // draft. Observe the rendered result too; an idle frame can still precede
        // that background command's completion callback.
        waitFor("RTL width rendered") {
            val rendered = key.fetchSemanticsNode().boundsInRoot
            rendered.left < bounds.left - 1f && kotlin.math.abs(rendered.right - bounds.right) < 1f
        }
        val after = key.fetchSemanticsNode().boundsInRoot
        assertTrue("saved RTL resize grows physically left", after.left < bounds.left - 1f)
        assertTrue("saved RTL resize keeps its physical right edge", kotlin.math.abs(after.right - bounds.right) < 1f)
        clickDesc("Undo"); waitFor("one Undo restores RTL size") { repo.config.draftJson() == before }
        waitFor("the undone RTL size renders") {
            val rendered = key.fetchSemanticsNode().boundsInRoot
            kotlin.math.abs(rendered.left - bounds.left) < 1f && kotlin.math.abs(rendered.right - bounds.right) < 1f
        }
        key.performTouchInput {
            down(androidx.compose.ui.geometry.Offset(3f, height - 3f))
            moveBy(androidx.compose.ui.geometry.Offset(-bounds.width / 2f, 0f)); cancel()
        }
        assertEquals("cancelled resizing does not save", before, repo.config.draftJson())
        assertTrue(kotlin.math.abs(key.fetchSemanticsNode().boundsInRoot.left - bounds.left) < 1f)
    }

    @Test fun repeatedPlacementsKeepTheirSelectionThroughMoveUndoRedoAndNavigation() {
        val layout = (repo.config.createLayout(1, 10) as dev.mollikey.core.config.EditResult.Applied).createdId!!
        val group = (repo.config.createGroup("Repeated keys", layout, "key-a") as dev.mollikey.core.config.EditResult.Applied).createdId!!
        repo.config.resizePlacement(group, 0, 0, 1, 2)
        repo.config.addPlacement(group, "key-a", 0, 2, columnSpan = 4)
        repo.config.addPlacement(group, "key-b", 0, 6, columnSpan = 2)
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("Library"); click("Groups"); click("Repeated keys")
        clickDesc("a, row 1, column 1"); menu("Key options", "Move or resize")
        listOf(4, 6, 7).forEach { column ->
            clickDesc("Move right") // passes the wider occurrence, then b, then into the gap
            seeDesc("a, row 1, column ${column + 1}, selected")
            assertTrue(ws().groups.single { it.id == group }.placements.any { it.buttonId == "key-a" && it.column == column && it.columnSpan == 2 })
        }
        val after = ws().groups.single { it.id == group }.placements
        val at = after.last { it.buttonId == "key-a" }
        seeDesc("a, row 1, column ${at.column + 1}, selected")
        clickDesc("Undo"); clickDesc("Redo")
        seeDesc("a, row 1, column ${at.column + 1}, selected")
        clickDesc("Edit key"); back()
        seeDesc("a, row 1, column ${at.column + 1}, selected")
    }

    /** D55: a shared pack shows its offer first and its keyboard is ready to find after installation. */
    @Test fun aPackSharedToMolliKeyIsShownThenInstalled() {
        repo.selectedKeyboardId = "english"
        val shared = Keyboard("shared-board", "Shared board", listOf("latin", "symbols", "emoji"),
            stateIds = listOf("case", "caps-lock"), languageProfileId = "en")
        val bytes = dev.mollikey.core.edit.PackArchive.write("org.example.shared", "Shared example", 1, licence = "CC0-1.0", attribution = null,
            workspace = Workspace(keyboards = listOf(shared)))
        val file = File(ctx.cacheDir, "shared/shared-example.mollikey").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        val share = android.content.Intent(android.content.Intent.ACTION_SEND).setClass(ctx, MainActivity::class.java)
            .setType("application/octet-stream").putExtra(android.content.Intent.EXTRA_STREAM, uri)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        main = ActivityScenario.launch(share)
        see("Shared example · v1", timeoutMs = 90000); see("Licence: CC0-1.0")
        assertTrue("nothing installed before Install", ws().packs.none { it.id == "org.example.shared" })
        click("Install", inDialog = true)
        see("Installed Shared example")
        assertTrue(ws().packs.any { it.id == "org.example.shared" })
        click("Keyboards")
        see("Shared board", timeoutMs = 10000)
        see("From Shared example")
        val stockCount = dev.mollikey.core.templates.Templates.workspace().keyboards.size
        waitFor("only shipped keyboards count as examples") { exists(hasContentDescription("Built-in examples, $stockCount")) }

        click("Shared board")
        seeDesc("Make a copy")
        clickDesc("Use this keyboard")
        waitFor("the installed keyboard to be selected") {
            repo.selectedKeyboardId == shared.id && repo.config.active().bundle.keyboard(shared.id).id == shared.id
        }
        back()

        click("New keyboard")
        click("Copy of…")
        val inPicker = hasAnyAncestor(isDialog())
        waitFor("the pack keyboard and its source in the copy picker") {
            exists(hasText("Shared board") and inPicker) &&
                exists(hasText("From Shared example", substring = true) and inPicker) &&
                exists(hasContentDescription("Built-in examples, $stockCount") and inPicker)
        }
        click("Shared board", inDialog = true)
        click("Create")
        val copyName = "My Shared board"
        waitFor("the personal copy to be saved") { ws().keyboards.any { it.name == copyName } }
        val copyId = ws().keyboards.single { it.name == copyName }.id
        see(copyName)
        seeDesc("Keyboard options")
        back()

        click("Library"); click("Packs")
        clickDesc("Remove Shared example"); click("Remove", inDialog = true)
        waitFor("pack removal to publish and preserve the personal copy") {
            val active = repo.config.active().bundle
            active.keyboards.none { it.id == shared.id } && active.keyboards.any { it.id == copyId }
        }
        click("Keyboards")
        see(copyName)
        assertTrue("removed pack's keyboard is absent", !exists(hasText(shared.name!!)))
        clickDesc("Undo")
        waitFor("Undo restores both keyboard IDs") {
            val active = repo.config.active().bundle
            active.keyboards.any { it.id == shared.id } && active.keyboards.any { it.id == copyId }
        }
        see("Shared board")
        see("From Shared example")
    }

    @Test fun libraryGroupCanBeAddedToACopyButCannotChangeAnInstalledKeyboard() {
        val config = repo.config
        val installed = Keyboard("locked-board", "Pack board", listOf("symbols"))
        val pack = dev.mollikey.core.edit.PackArchive.write("org.example.locked", "Fixture pack", 1,
            licence = "CC0-1.0", attribution = null, workspace = Workspace(keyboards = listOf(installed)))
        assertTrue(config.installPack(pack) is dev.mollikey.core.config.PackResult.Installed)
        val layout = (config.createLayout(1, 4) as dev.mollikey.core.config.EditResult.Applied).createdId!!
        val groupTitle = "Personal row for a copy"
        val groupId = (config.createGroup(groupTitle, layout, "key-a") as dev.mollikey.core.config.EditResult.Applied).createdId!!
        val packBoard = ws().keyboards.single { it.id == installed.id }
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("Library"); click("Groups"); click(groupTitle)
        menu("Group options", "Add to keyboard")
        see("New keyboard")
        val inDialog = hasAnyAncestor(isDialog())
        val explained = exists(hasText("Copy to edit · From Fixture pack") and inDialog)
        val before = config.draftJson()
        val undo = config.undoLabel()
        click("Pack board", inDialog = true)
        waitFor("the copy action or a change to the installed keyboard") {
            exists(hasContentDescription("Make a copy")) || ws().keyboards.single { it.id == installed.id } != packBoard
        }
        assertEquals("Library must leave the installed keyboard intact", packBoard, ws().keyboards.single { it.id == installed.id })
        assertEquals(before, config.draftJson())
        assertEquals(undo, config.undoLabel())
        assertTrue("the chooser explains the pack and how to edit a copy", explained)

        clickDesc("Make a copy"); click("OK", inDialog = true)
        val copyTitle = "My Pack board"
        waitFor("the editable copy to be saved") { ws().keyboards.any { it.name == copyTitle } }
        val copy = ws().keyboards.single { it.name == copyTitle }
        val copyId = copy.id
        assertTrue("the personal copy owns its original group", copy.groupIds.single() != packBoard.groupIds.single())
        see(copyTitle); seeDesc("Keyboard options")
        back(); seeDesc("Group options")
        menu("Group options", "Add to keyboard")
        click(copyTitle, inDialog = true)
        waitFor("the personal copy to receive the group in the active keyboard") {
            groupId in config.active().bundle.keyboard(copyId).navigableGroupIds
        }
        assertEquals(packBoard, ws().keyboards.single { it.id == installed.id })
        assertEquals(copy.groupIds + groupId, ws().keyboards.single { it.id == copyId }.groupIds)
        clickDesc("Undo")
        waitFor("one Undo removes the added group from the copy") {
            ws().keyboards.single { it.id == copyId }.groupIds == copy.groupIds &&
                groupId !in config.active().bundle.keyboard(copyId).navigableGroupIds
        }
    }

    @Test fun libraryGroupDeletionCannotRemoveAGroupFromAnInstalledKeyboard() {
        val config = repo.config
        val layout = (config.createLayout(1, 4) as dev.mollikey.core.config.EditResult.Applied).createdId!!
        val groupName = "Personal row used by a pack"
        val groupId = (config.createGroup(groupName, layout, "key-a") as dev.mollikey.core.config.EditResult.Applied).createdId!!
        val installed = Keyboard("pack-reference-board", "Pack reference board", listOf("symbols", groupId),
            stateIds = listOf("case", "caps-lock"))
        val pack = dev.mollikey.core.edit.PackArchive.write("org.example.packreference", "Reference fixture", 1,
            licence = "CC0-1.0", attribution = null, workspace = Workspace(keyboards = listOf(installed)))
        assertTrue(config.installPack(pack) is dev.mollikey.core.config.PackResult.Installed)
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("Library"); click("Groups"); click(groupName)
        val before = config.draftJson()
        val undo = config.undoLabel()
        menu("Group options", "Delete"); click("Delete", inDialog = true)

        val dependency = hasText("Pack reference board”, which is installed from a pack", substring = true)
        waitFor("the installed dependency or a changed draft") {
            exists(dependency) || ws().groups.none { it.id == groupId }
        }
        assertEquals("deletion must preserve the installed keyboard", installed, ws().keyboards.single { it.id == installed.id })
        assertEquals(before, config.draftJson())
        assertEquals(undo, config.undoLabel())
        assertTrue("the refusal names the installed keyboard", exists(dependency))
    }

    @Test fun aTemplateADeadEndGroupDragUndoAndDelete() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("New keyboard"); type("Name", "Pad"); click("Number pad"); click("Create")
        see("Created the keyboard “Pad”")
        val pad = ws().keyboards.single { it.name == "Pad" }
        assertEquals(12, ws().groups.single { it.id == pad.groupIds.single() }.placements.size)

        // A second group nothing opens: flagged, and fixed in one tap.
        click("New group"); type("Name", "Food"); type("First key", "bread"); click("Create")
        see("Created the group “Food”"); back()
        see("Unreachable"); clickDesc("Add keys to go there and back")
        see("Added a key to open Food"); assertTrue(!exists(hasText("Unreachable", substring = true)))

        // Drag "bread" one cell right on the grid (onto the back key in its row: D71, they change places), then undo and redo.
        click("Food")
        val start = ws().groups.single { it.name == "Food" }.placements.single { p -> ws().buttons.single { it.id == p.buttonId }.presentation.text == "bread" }
        val bread = compose.onAllNodes(hasContentDescription("bread, row 1", substring = true)).onFirst()
        val back = compose.onAllNodes(hasContentDescription("Back, row 1", substring = true)).onFirst()
        val backLeft = back.getBoundsInRoot().left; val cell = backLeft - bread.getBoundsInRoot().left   // the two sit side by side
        bread.performTouchInput { down(center); repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(width / 10f, 0f)) } }
        // D71 live preview: with the finger still down, the back key has already slid into the space bread is leaving.
        compose.mainClock.advanceTimeBy(1000)
        assertEquals("the neighbour shows where the drop puts it", (backLeft - cell).value, back.getBoundsInRoot().left.value, 2f)
        assertEquals("nothing is saved before the finger lifts", start.column, ws().groups.single { it.name == "Food" }.placements
            .single { p -> ws().buttons.single { it.id == p.buttonId }.presentation.text == "bread" }.column)
        bread.performTouchInput { up() }
        see("Moved.")   // the back key sat in the next cell: in the same row the two change places
        fun breadColumn() = ws().groups.single { it.name == "Food" }.placements.single { p -> ws().buttons.single { it.id == p.buttonId }.presentation.text == "bread" }.column
        assertEquals(start.column + 1, breadColumn())
        // The message bar's Undo, then the top bar's Redo, which says what it brings back.
        clickDesc("Undo"); see("Undone: Moved"); assertEquals(start.column, breadColumn())
        clickDesc("Redo: Moved"); see("Redone"); assertEquals(start.column + 1, breadColumn())
        clickDesc("Undo: Moved"); see("Undone: Moved"); assertEquals(start.column, breadColumn())
        // The same move for screen readers (D71, WCAG 2.2 SC 2.5.7): a named action instead of a drag.
        val actions = compose.onAllNodes(hasContentDescription("bread, row 1", substring = true)).onFirst().fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
        val moveRight = actions.single { it.label.startsWith("Move right") }
        assertEquals("names the key it passes", "Move right, after ‘‹ Back’", moveRight.label)
        compose.runOnUiThread { moveRight.action() }
        see("Moved."); waitFor("bread one cell right", 10000) { breadColumn() == start.column + 1 }
        clickDesc("Undo: Moved"); waitFor("back again", 10000) { breadColumn() == start.column }

        // Delete your own key (the group keeps its other key) and then the group.
        clickDesc("bread, row 1"); clickDesc("Edit key")
        menu("Key options", "Delete"); click("Delete", inDialog = true); see("Deleted “bread”")
        assertTrue(ws().buttons.none { it.presentation.text == "bread" })
        // The group can't go while a key still opens it, and the refusal says which key.
        menu("Group options", "Delete"); click("Delete", inDialog = true)
        see("goes to this group"); assertTrue(ws().groups.any { it.name == "Food" })
        keyboardHasTheChanges()
    }

    private fun clickEffectMenuItem(item: String) {
        val m = hasClickAction() and (hasText(item) or hasAnyDescendant(hasText(item))) and !hasAnyAncestor(isDialog())
        waitFor("menu item '$item'") { compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val target = compose.onAllNodes(m, useUnmergedTree = true).onLast()
        runCatching { target.performScrollTo() }
        target.assertIsDisplayed().performClick()
        compose.waitForIdle()
    }

    private fun clickDialogChip(contentDescription: String) {
        val m = hasContentDescription(contentDescription) and hasClickAction() and hasAnyAncestor(isDialog())
        waitFor("dialog chip [$contentDescription]") { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(m).performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test fun effectDialogAuthorsSetStateAndResetWithScopedChipsAndLiveValidation() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("English"); click("Latin letters")
        clickDesc("a, row 2"); clickDesc("Edit key")
        click("Everywhere")
        clickDesc("Show More interactions")
        clickDesc("Add a gesture")
        clickEffectMenuItem("Long-press")
        see("Long-press does…")

        compose.onAllNodes(hasText("Type text") and hasClickAction() and hasAnyAncestor(isDialog())).onLast().performClick()
        compose.waitForIdle()
        clickEffectMenuItem("Set a state and reset another")
        see("Choose a state first.")

        val resetSameState = hasContentDescription("State to reset: caps-lock") and hasAnyAncestor(isDialog())
        assertTrue(exists(hasContentDescription("State: case") and hasAnyAncestor(isDialog())))
        assertTrue(exists(hasContentDescription("State to reset: case") and hasAnyAncestor(isDialog())))

        clickDialogChip("State: caps-lock")
        compose.onNode(resetSameState).assertDoesNotExist()
        assertTrue(exists(hasContentDescription("Value: off") and hasAnyAncestor(isDialog())))
        assertTrue(exists(hasContentDescription("Value: on") and hasAnyAncestor(isDialog())))
        clickDialogChip("Value: on")

        // Switching stateId clears stale value ("on" is not a value of "case") and keeps Save disabled until valid.
        clickDialogChip("State: case")
        see("Fill in every field.")
        val saveBtn = hasText("Save") and hasClickAction() and hasAnyAncestor(isDialog())
        compose.onNode(saveBtn).assertIsNotEnabled()

        clickDialogChip("Value: upper")
        compose.onNode(saveBtn).assertIsNotEnabled()
        clickDialogChip("State to reset: caps-lock")
        see("Result: Sets case to upper and resets caps-lock")
        compose.onNode(saveBtn).assertIsEnabled()

        click("Save", inDialog = true)
        see("Gesture saved.")
        waitFor("SetStateAndReset saved on key-a") {
            val w = ws()
            val keyA = w.buttons.single { it.id == "key-a" }
            val lp = keyA.bindings.firstOrNull { it.trigger == Trigger.LONG_PRESS } ?: return@waitFor false
            w.effects.firstOrNull { it.id == lp.effectId } ==
                Effect.SetStateAndReset(lp.effectId, "case", "upper", "caps-lock")
        }
        keyboardHasTheChanges()
    }

    @Test fun effectDialogBlocksInvalidEffectsAndShowsInlineProblem() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("English"); click("Latin letters")
        clickDesc("a, row 2"); clickDesc("Edit key")
        click("Everywhere")
        clickDesc("Show More interactions")
        val saveBtn = hasText("Save") and hasClickAction() and hasAnyAncestor(isDialog())
        val beforeCancel = repo.config.draftJson()

        // D31 negative control 1: SelectCandidate with negative index (-1) shows problem inline and disables Save.
        clickDesc("Add a gesture")
        clickEffectMenuItem("Double-tap")
        see("Double-tap does…")
        compose.onAllNodes(hasText("Type text") and hasClickAction() and hasAnyAncestor(isDialog())).onLast().performClick()
        compose.waitForIdle()
        clickEffectMenuItem("Choose a suggestion")
        type("Suggestion (0 is the first)", "-1", inDialog = true)
        see("SelectCandidate needs an index of 0 or more")
        compose.onNode(saveBtn).assertIsNotEnabled()
        click("Cancel", inDialog = true)
        assertEquals(beforeCancel, repo.config.draftJson())

        // D31 negative control 2: SetStateAndReset with only one state in the workspace shows hint and disables Save.
        main?.close(); main = null
        val singleStateWs = Workspace(
            builtInVersion = dev.mollikey.core.templates.Templates.VERSION,
            keyboards = listOf(Keyboard("single-state-board", "Single state board", listOf("single-state-group"), stateIds = listOf("only-mode"))),
            layouts = listOf(Layout("single-state-grid", 1, 1)),
            groups = listOf(Group("single-state-group", "Single keys", "single-state-grid", listOf(Placement("single-key", 0, 0)))),
            buttons = listOf(Button("single-key", presentation = Presentation("k"), bindings = listOf(Binding(Trigger.TAP, "single-tap")))),
            effects = listOf(Effect.CommitText("single-tap", "k")),
            states = listOf(StateDef("only-mode", listOf("off", "on"), "off")),
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(singleStateWs)) is dev.mollikey.core.config.CheckResult.Checked)
        val beforeSingleCancel = repo.config.draftJson()
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("Single state board"); click("Single keys")
        clickDesc("k, row 1"); clickDesc("Edit key")
        clickDesc("Show More interactions")
        clickDesc("Add a gesture")
        clickEffectMenuItem("Long-press")
        see("Long-press does…")
        compose.onAllNodes(hasText("Type text") and hasClickAction() and hasAnyAncestor(isDialog())).onLast().performClick()
        compose.waitForIdle()
        clickEffectMenuItem("Set a state and reset another")
        clickDialogChip("State: only-mode")
        see("Need another state to reset.")
        compose.onNode(saveBtn).assertIsNotEnabled()
        click("Cancel", inDialog = true)
        assertEquals(beforeSingleCancel, repo.config.draftJson())
    }

    @Test fun effectDialogAuthorsSwitchKeyboardAction() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        click("English"); click("Latin letters")
        clickDesc("a, row 2"); clickDesc("Edit key")
        click("Everywhere")
        clickDesc("Show More interactions")
        clickDesc("Add a gesture")
        clickEffectMenuItem("Long-press")
        see("Long-press does…")

        compose.onAllNodes(hasText("Type text") and hasClickAction() and hasAnyAncestor(isDialog())).onLast().performClick()
        compose.waitForIdle()
        clickEffectMenuItem("Switch keyboard")
        clickDialogChip("Keyboard: Français")
        see("Result: Switches to Français")
        click("Save", inDialog = true)
        see("Gesture saved.")
        waitFor("SetKeyboard saved on key-a") {
            val w = ws()
            val keyA = w.buttons.single { it.id == "key-a" }
            val lp = keyA.bindings.firstOrNull { it.trigger == Trigger.LONG_PRESS } ?: return@waitFor false
            w.effects.firstOrNull { it.id == lp.effectId } == Effect.SetKeyboard(lp.effectId, "french")
        }
        keyboardHasTheChanges()
    }

    @Test fun largerSystemFontScaleKeepsNavigationBackAndControlsAccessible() {
        fun shell(cmd: String): String =
            android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd))
                .use { it.readBytes().decodeToString() }.trim()
        val before = shell("settings get system font_scale").takeIf { it.isNotBlank() && it != "null" } ?: "1.0"
        shell("settings put system font_scale 1.3")
        try {
            main = ActivityScenario.launch(MainActivity::class.java)
            see("Your keyboards", timeoutMs = 90000)
            click("English")
            seeDesc("Back to Keyboards")
            val backNode = compose.onNodeWithContentDescription("Back to Keyboards", useUnmergedTree = true).fetchSemanticsNode()
            val density = ctx.resources.displayMetrics.density
            assertTrue(
                "Back button touch height (${backNode.boundsInRoot.height / density}dp) must be >= 48dp",
                backNode.boundsInRoot.height / density >= 47.5f,
            )
            click("Latin letters")
            clickDesc("q, row 1"); clickDesc("Edit key")
            seeDesc("Back to Latin letters")
            clickDesc("Back to Latin letters")
            seeDesc("Back to English")
            clickDesc("Back to English")
            seeDesc("Back to Keyboards")
            clickDesc("Back to Keyboards")
            see("Your keyboards")
        } finally {
            main?.close()
            main = null
            shell("settings put system font_scale $before")
        }
    }

    @Test fun styleOverrideDecimalValidationGroupResetAndKeySpokenFlush() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        // Navigate to English -> Latin letters -> More settings -> Style override (CB-3, G4, CB-2).
        click("English"); click("Latin letters")
        clickDesc("Show More settings")
        // Expand Look row (Cascaded rows: Timing [0], Key height [1], Look [2], Feedback [3]).
        compose.onAllNodes(hasContentDescription("Set for this group") and hasClickAction())[2]
            .performScrollTo().performClick()
        click("Full style override…")
        val cornerField = hasSetTextAction() and hasText("Corner radius", substring = true) and hasAnyAncestor(isDialog())
        waitFor("Corner radius field") { compose.onAllNodes(cornerField).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(cornerField).performScrollTo().performTextReplacement("12.")
        compose.waitForIdle()
        // CB-2: decimal point is preserved mid-typing ("12." stays "12.", not stripped to "12").
        assertEquals("12.", compose.onNode(cornerField).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        compose.onNode(cornerField).performTextReplacement("12.5")
        // Invalid out-of-range weight disables Save.
        val weightField = hasSetTextAction() and hasText("Text weight", substring = true) and hasAnyAncestor(isDialog())
        compose.onNode(weightField).performScrollTo().performTextReplacement("999")
        compose.onNode(hasText("Save") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsNotEnabled()
        compose.onNode(weightField).performTextReplacement("")
        click("Save", inDialog = true)
        see("Group style overrides saved.")

        // CB-3: non-colour group override enables "Use the keyboard's setting" Reset!
        assertEquals(12.5f, ws().groups.single { it.id == "latin" }.styleOverride?.cornerRadiusDp)
        clickDesc("Use the keyboard's setting")
        waitFor("group style override reset") { ws().groups.single { it.id == "latin" }.styleOverride == null }

        // CB-4: Spoken name flushes immediately on navigating back without waiting 700ms.
        clickDesc("q, row 1"); clickDesc("Edit key")
        click("Everywhere")
        click("More settings")
        val spokenField = hasSetTextAction() and hasText("Spoken name", substring = true)
        waitFor("Spoken name field") { compose.onAllNodes(spokenField).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(spokenField).performScrollTo().performTextReplacement("Queen key")
        clickDesc("Back to Latin letters")
        waitFor("spoken name flushed on dispose") {
            ws().buttons.single { it.id == "key-q" }.presentation.contentDescription == "Queen key"
        }
    }

    @Test fun groupMultiSelectRemoveSteadyBarSettingsSearchAndTryTyping() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)

        // N6b: Setup card offers "Try typing" when MolliKey is active.
        if (exists(hasText("Try typing"))) {
            click("Try typing")
            see("Try typing with MolliKey")
            click("Hide")
        }

        // CB-8: Steady bar toggle on English keyboard.
        click("English")
        clickDesc("Steady bar")
        waitFor("barSteady saved on English") { ws().keyboards.single { it.id == "english" }.barSteady }

        // G7: Group multi-select batch remove keys.
        click("Latin letters")
        clickDesc("Group options")
        compose.onNode(hasText("Select keys") and hasClickAction()).performClick()
        clickDesc("q, row 1")
        click("Remove selected")
        waitFor("key-q placement removed") {
            ws().groups.single { it.id == "latin" }.placements.none { it.buttonId == "key-q" }
        }

        // G8: Searchable Settings + all InteractionTiming sliders.
        clickDesc("Back to English"); clickDesc("Back to Keyboards")
        click("Settings")
        val findField = hasSetTextAction() and hasText("Find a setting", substring = true)
        waitFor("Settings search field") { compose.onAllNodes(findField).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(findField).performTextReplacement("Double-tap")
        compose.waitForIdle()
        see("Double-tap window")
        compose.onNode(findField).performTextReplacement("")
        compose.waitForIdle()
        compose.onNode(hasText("Repeat interval")).performScrollTo()
        see("Repeat interval")
    }

    @Test fun variantSymbolStyleCreationAndDeliveryPolicyCrud() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)

        // G5: Create empty-text symbol-only StateVariant and style it via UI.
        click("English"); click("Latin letters")
        clickDesc("q, row 1"); clickDesc("Edit key")
        click("Everywhere")
        click("More settings")
        clickDesc("Show something else in a state")
        see("Add state variant")
        compose.onNode(hasContentDescription("case = upper") and hasClickAction() and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .also { runCatching { it.performScrollTo() } }.performClick()
        clickDesc("Variant symbol Settings", inDialog = true)
        click("Add", inDialog = true)
        waitFor("symbol-only variant added") {
            ws().buttons.single { it.id == "key-q" }.stateVariants.any { it.presentation?.symbol != null && it.presentation?.text == null }
        }

        // G6 + CB-7: Library -> Phrases -> New phrase… -> New delivery (commitAudio + textIfMediaRefused) -> Edit -> None -> Delete.
        clickDesc("Back to Latin letters"); clickDesc("Back to English"); clickDesc("Back to Keyboards")
        click("Library")
        click("Phrases")
        click("New phrase…")
        see("New phrase")
        click("New delivery…", inDialog = true)
        see("New delivery")
        click("Insert its audio", inDialog = true)
        click("Type words if media refused", inDialog = true)
        click("Create", inDialog = true)
        see("Delivery created.")
        click("Edit delivery…", inDialog = true)
        waitFor("Edit delivery dialog") { compose.onAllNodes(hasText("Edit delivery", substring = false) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
        click("Delete delivery", inDialog = true)
        see("Delivery deleted.")
        compose.onAllNodes(hasText("None") and hasClickAction() and hasAnyAncestor(isDialog())).onLast().assertIsDisplayed()
        click("Cancel", inDialog = true)
    }

    @Test fun dvorakTemplateDoubleSpaceSettingAndGroupTitlePickers() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)

        // G10: Double-space period opt-in toggle in Settings.
        click("Settings")
        clickDesc("Double-space inserts period")
        waitFor("doubleSpacePeriod saved") { ws().app.doubleSpacePeriod == true }
        clickDesc("Back to Keyboards")

        // G10: Dvorak (English) template creation with all 26 letters.
        click("New keyboard")
        type("Name", "My Dvorak")
        click("Dvorak (English)")
        click("Create")
        see("My Dvorak")
        waitFor("My Dvorak keyboard created") {
            val board = ws().keyboards.firstOrNull { it.name == "My Dvorak" } ?: return@waitFor false
            val grp = ws().groups.firstOrNull { it.id == board.groupIds.firstOrNull() } ?: return@waitFor false
            val texts = grp.placements.mapNotNull { p -> ws().buttons.firstOrNull { it.id == p.buttonId }?.presentation?.text }.toSet()
            ('a'..'z').all { it.toString() in texts }
        }

        // CB-5: Group picker uses human-readable groupTitle (not raw popup group ID).
        click("Dvorak (English)")
        clickDesc("p, row 1")
        clickDesc("Edit key")
        clickDesc("Change")
        clickDesc("Go to a group")
        see("Keys: é · è · ê · ë")
    }

    @Test fun d41GroupVariantVisualAuthoringSupportsKeyReplacementBindingOverrideUndoAndLiveActivation() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)
        clickDesc("Built-in examples"); click("English"); click("Latin letters")
        val beforeBase = ws().groups.single { it.id == "latin" }
        menu("Group options", "Create language version")
        type("Name", "My Spanish", inDialog = true)
        click("OK", inDialog = true)

        see("My Spanish")
        see("Based on Latin letters")
        see("Open Latin letters")
        see("Key overrides")

        // Add a Long-press override on 'n' -> types 'ñ'.
        click("Add key override")
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("n"))
        click("n", inDialog = true)
        click("Override a gesture", inDialog = true)
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Long-press"))
        click("Long-press", inDialog = true)
        see("Long-press does…")
        type("Text", "ñ", inDialog = true)
        click("Save", inDialog = true)
        see("Long-press: Types “ñ”")
        waitFor("Long-press override saved in My Spanish") {
            val v = ws().groupVariants.single { it.name == "My Spanish" }
            v.overrides.any { it.buttonId == "key-n" && it.trigger == Trigger.LONG_PRESS && it.effectId != null }
        }
        assertEquals("Base group must remain unchanged", beforeBase, ws().groups.single { it.id == "latin" })

        // Add a key replacement override on 'q' -> 'k'.
        click("Add key override")
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("q"))
        click("q", inDialog = true)
        click("Replace with another key", inDialog = true)
        type("Find", "k", inDialog = true)
        clickDesc("Built-in examples", inDialog = true)
        val pickK = (hasText("k") or hasAnyDescendant(hasText("k"))) and hasClickAction() and !hasSetTextAction() and hasAnyAncestor(isDialog())
        compose.onAllNodes(pickK).onFirst().performScrollTo().performClick(); compose.waitForIdle()
        see("Replaced by k")
        waitFor("Replacement override saved in My Spanish") {
            val v = ws().groupVariants.single { it.name == "My Spanish" }
            v.overrides.any { it.buttonId == "key-q" && it.replaceWithButtonId == "key-k" }
        }
        keyboardHasTheChanges()

        // Undo / Redo round-trip on GroupVariantScreen.
        clickDesc("Undo")
        waitFor("Undo removes replacement override") {
            ws().groupVariants.single { it.name == "My Spanish" }.overrides.none { it.buttonId == "key-q" && it.replaceWithButtonId != null }
        }
        clickDesc("Redo")
        waitFor("Redo restores replacement override") {
            ws().groupVariants.single { it.name == "My Spanish" }.overrides.any { it.buttonId == "key-q" && it.replaceWithButtonId == "key-k" }
        }

        // Reset replacement and remove gesture override.
        clickDesc("Reset replacement for q")
        waitFor("Reset clears replacement override") {
            ws().groupVariants.single { it.name == "My Spanish" }.overrides.none { it.buttonId == "key-q" }
        }
        clickDesc("Remove Long-press override for n")
        waitFor("Remove clears binding override") {
            ws().groupVariants.single { it.name == "My Spanish" }.overrides.isEmpty()
        }

        // Library -> Groups lists Language versions including Latin letters (French).
        click("Library"); click("Groups")
        compose.onNode(hasText("Language versions")).performScrollTo()
        click("Latin letters (French)")
        see("Based on Latin letters")
        see("Key overrides")
    }

    @Test fun ux06KeyScreenScopeGateGrammarAndNoFalsePrecheck() {
        main = ActivityScenario.launch(MainActivity::class.java)
        see("Your keyboards", timeoutMs = 90000)

        // Single-placement shared key: singular grammar "In 1 place" + no false Everywhere pre-check after Only this group.
        clickDesc("Built-in examples"); click("English"); click("Latin letters")
        clickDesc("q, row 1"); clickDesc("Edit key")
        see("In 1 place")
        assertTrue("Singular grammar must not say In 1 places", !exists(hasText("In 1 places", substring = true)))
        click("Only this group")
        waitFor("detached key fields become editable") { hasEditableLabel() }
        assertTrue(
            "Everywhere must not be falsely pre-checked after choosing Only this group",
            compose.onAllNodes(hasText("Everywhere") and isSelected()).fetchSemanticsNodes().isEmpty(),
        )

        // Opening a shared key from Library -> Keys (spot == null) shows non-blank explanation + Return to group.
        click("Library"); click("Keys")
        type("Find", "a")
        clickDesc("Built-in examples")
        val keyA = (hasText("a") or hasAnyDescendant(hasText("a"))) and hasClickAction() and !hasSetTextAction()
        compose.onAllNodes(keyA).onFirst().performScrollTo().performClick(); compose.waitForIdle()
        see("Everywhere")
        see("Return to group")
        click("Return to group")
        see("Latin letters")
    }
}
