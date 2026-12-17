package dev.mollikey.app

import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.data.Repository
import dev.mollikey.app.Readiness
import dev.mollikey.app.ime.MolliKeyImeService
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End to end on a device: real IME, real touch injection, real EditText.
 * Oracle: the host EditText's text. Never the IME's own state.
 */
@RunWith(AndroidJUnit4::class)
class ImeEndToEndTest {
    @get:org.junit.Rule val clipboardSafety = DeviceClipboardSafety()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ui = inst.uiAutomation
    private val ctx = inst.targetContext
    private val repo = Repository.get(ctx)
    private val ime = "${ctx.packageName}/.ime.MolliKeyImeService"
    private lateinit var scenario: ActivityScenario<TestHostActivity>

    /** Runs a shell command and waits for it to finish (reading to EOF). */
    private fun shell(cmd: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    @Before fun enableIme() {
        // Personal-device runs can suppress unrelated clipboard reads; the device backup restores this preference.
        if (InstrumentationRegistry.getArguments().getString("preserveDeviceClipboard") == "true") repo.clipboardChips = false
        // Re-bind the IME so the service runs in this instrumented process (a previous process may still hold it).
        // Android registers a freshly installed keyboard a moment after the install: until it lists ours, enabling it
        // fails ("Unknown input method") and every test would run without MolliKey. Wait for it, then require success.
        val listed = SystemClock.uptimeMillis() + 30000
        while (ime.substringAfter('/').let { svc -> shell("ime list -a -s").lines().none { it.trim() == ime || it.trim().endsWith(svc) } } &&
            SystemClock.uptimeMillis() < listed) SystemClock.sleep(250)
        shell("ime disable $ime")
        shell("ime enable $ime").let { check(!it.contains("Unknown")) { "MolliKey's keyboard isn't registered: $it" } }
        shell("ime set $ime").let { check(!it.contains("Unknown")) { "MolliKey can't be selected: $it" } }
        // Disabling the old binding can deliver a delayed default-IME change. Require Android's stored selection,
        // and reissue this explicit test setup if that change overtakes the first set command.
        val selectionDeadline = SystemClock.uptimeMillis() + 20000
        while (shell("settings get secure default_input_method").trim() != ime && SystemClock.uptimeMillis() < selectionDeadline) {
            shell("ime enable $ime"); shell("ime set $ime"); SystemClock.sleep(250)
        }
        check(shell("settings get secure default_input_method").trim() == ime) { "Android did not select MolliKey" }
        // Emulators may report a hardware keyboard; soft keyboards then stay hidden unless this user setting is on.
        shell("settings put secure show_ime_with_hard_keyboard 1")
        repo.config.saveDraftJson(Codec.encode(Templates.workspace())); repo.config.activate().also { assertTrue(it.toString(), it is ActivateResult.Activated) }
    }

    @After fun close() { if (::scenario.isInitialized) scenario.close() }

    private fun open(keyboard: String, probe: String = "⌫") {
        probeKey = probe
        repo.selectedKeyboardId = keyboard
        scenario = ActivityScenario.launch(TestHostActivity::class.java)
        waitFor("Android has selected MolliKey") { shell("settings get secure default_input_method").trim() == ime }
        waitFor("keyboard '$keyboard' visible") {
            val s = TestHooks.ime()?.let(TestHooks::currentSession)
            s != null && s.keyboard.id == keyboard && TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, probe) } != null
        }
        settle()
    }

    /**
     * The IME window animates and re-lays out after any context change (opening, a new field, a reload). What can be
     * observed is required first: the host sees the IME in its raw insets with no IME animation running (D36). That
     * is not sufficient, though. The system's own "shown" event (ImeTracker `onShown`, not public API) can come after
     * it, and a first tap or edit sent in that gap was lost (traced twice in full runs). So the key positions must also
     * stay still for 800 ms: a documented heuristic for the one step no public signal covers, not a readiness signal.
     */
    /** The key whose position shows the keyboard has settled (any key on the keyboard under test). */
    private var probeKey = "⌫"
    private fun settle() {
        var last: Pair<Float, Float>? = null; var stable = 0
        waitFor("keyboard to settle") {
            var hostSettled = false; scenario.onActivity { hostSettled = it.imeSettled() }
            val c = TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, probeKey) }
            stable = if (hostSettled && c != null && c == last) stable + 1 else 0; last = c
            stable >= 8
        }
    }

    private fun touchesFinished(): Int { var n = 0; inst.runOnMainSync { n = (TestHooks.ime()?.let(TestHooks::keyboardView)?.let(TestHooks::touchesFinished)) ?: 0 }; return n }

    /**
     * After a touch sequence: wait until the keyboard has handled its release, then until the host has applied the
     * edits it sent. "Handled" only means sent: edits travel the input connection asynchronously. Calls on one
     * connection are delivered in order, so a synchronous call returns only after every earlier edit has been applied:
     * an observable barrier, not a sleep (test-only read).
     */
    private fun awaitTouchHandled(before: Int) {
        waitFor("touch handled", 5000) { ((TestHooks.ime()?.let(TestHooks::keyboardView)?.let(TestHooks::touchesFinished)) ?: 0) > before }
        awaitEditsApplied()
    }

    private fun awaitEditsApplied() {
        TestHooks.ime()?.currentInputConnection?.getTextBeforeCursor(1, 0)
        inst.waitForIdleSync()
    }

    /** Wait until the IME has been told about the editor's selection (it tracks selection from onUpdateSelection). */
    private fun awaitImeSelection(start: Int, end: Int) =
        waitFor("IME to see selection $start..$end", 5000) { TestHooks.ime()?.let(TestHooks::selection) == (start to end) }

    private fun waitFor(what: String, timeoutMs: Long = 15000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            var ok = false; inst.runOnMainSync { ok = cond() }; if (ok) return
            SystemClock.sleep(100)
        }
        var diag = ""
        inst.runOnMainSync {
            val svc = TestHooks.ime()
            diag = "service=${svc != null} session=${svc?.let(TestHooks::currentSession)?.keyboard?.id} group=${svc?.let(TestHooks::currentSession)?.state?.groupId} " +
                "del=${svc?.let { TestHooks.keyCenterOnScreen(it, "⌫") }} selected=${repo.selectedKeyboardId} gen=${repo.config.active().generation} " +
                "popup=${svc?.let(TestHooks::currentSession)?.state?.popupGroupId} touches=${svc?.let(TestHooks::keyboardView)?.let { "${TestHooks.touchesStarted(it)} started/${TestHooks.touchesFinished(it)} finished" }} " +
                "composingLength=${svc?.let(TestHooks::currentSession)?.engine?.composing?.length} imeSelection=${svc?.let(TestHooks::selection)} " +
                "inputType=${svc?.currentInputEditorInfo?.inputType} initialCaps=${svc?.currentInputEditorInfo?.initialCapsMode} " +
                "hostCaps=${if (svc?.let(TestHooks::currentSession)?.inSensitiveField == false) svc.currentInputConnection?.getCursorCapsMode(android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) else null} " +
                "readiness: ${Readiness.timeline()}"
        }
        if (::scenario.isInitialized) scenario.onActivity { diag += " editorLength=${it.editor.length()} hostImeSettled=${it.imeSettled()}" }
        throw AssertionError("Timed out waiting for $what [$diag]")
    }

    private fun center(label: String): Pair<Float, Float> {
        var c: Pair<Float, Float>? = null
        waitFor("key '$label'", 5000) { c = TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, label) }; c != null }
        return c!!
    }

    private fun inject(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long = SystemClock.uptimeMillis(), sync: Boolean = true) {
        if (action == MotionEvent.ACTION_DOWN) android.util.Log.i("MolliKeyTest", "inject DOWN at $x,$y")
        val e = MotionEvent.obtain(downTime, eventTime, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        assertTrue(ui.injectInputEvent(e, sync)); e.recycle()
    }

    private fun tap(label: String) {
        val (x, y) = center(label); val t = SystemClock.uptimeMillis(); val n = touchesFinished()
        android.util.Log.i("MolliKeyTest", "tap '$label' at $x,$y (touches=$n, editor='${text()}')")   // test fixtures only
        inject(MotionEvent.ACTION_DOWN, x, y, t); SystemClock.sleep(40); inject(MotionEvent.ACTION_UP, x, y, t)   // a 40 ms press
        awaitTouchHandled(n)
    }

    private fun type(s: String) = s.forEach { tap(it.toString()) }

    private fun text(): String { var t = ""; scenario.onActivity { t = it.editor.text.toString() }; return t }

    @Test fun englishTypingShiftAndDelete() {
        open("english")
        type("hi"); tap("space"); tap("⇧"); type("There"); tap("⌫")
        assertEquals("hi Ther", text())
    }

    @Test fun alignedRowsReachTheRealKeyboardAndHistoryRestoresTheirTouchPositions() {
        val config = repo.config
        assertTrue(config.edit { w ->
            w.copy(layouts = w.layouts + Layout("alignment-grid", 1, 10),
                groups = w.groups + Group("alignment-group", layoutId = "alignment-grid",
                    placements = ('a'..'i').mapIndexed { i, c -> Placement("key-$c", 0, i) }),
                keyboards = w.keyboards + Keyboard("alignment-board", groupIds = listOf("alignment-group"), stateIds = w.states.map { it.id }))
        } is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(config.activate() is ActivateResult.Activated)
        open("alignment-board", probe = "a")
        val before = center("a")
        assertTrue(config.setRowAlignment("alignment-group", setOf(0), RowAlignment.CENTRE) is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(config.activate() is ActivateResult.Activated)
        waitFor("centred keys reach the IME") { TestHooks.ime()?.let(TestHooks::currentSession)?.activeGroup?.columns == 20 }
        settle()
        assertTrue("real touch position moved by half a key", center("a").first > before.first + 1f)
        tap("a"); tap("i"); assertEquals("ai", text())
        assertTrue(config.undo() is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(config.activate() is ActivateResult.Activated)
        waitFor("undone geometry reaches the IME") { TestHooks.ime()?.let(TestHooks::currentSession)?.activeGroup?.columns == 10 }
        settle(); assertEquals(before.first, center("a").first, 1f)
        tap("b"); assertEquals("aib", text())
    }

    @Test fun halfWidthAndJoinedNewKeysReachTheRealImeAndUndoRestoresTheCoarseGrid() {
        val config = repo.config
        assertTrue(config.edit { w -> w.copy(layouts = w.layouts + Layout("half-grid", 2, 10),
            groups = w.groups + Group("half-group", layoutId = "half-grid", placements = listOf(
                Placement("key-a", 0, 0), Placement("key-b", 0, 3))),
            keyboards = w.keyboards + Keyboard("half-board", groupIds = listOf("half-group"), stateIds = w.states.map { it.id }))
        } is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(config.activate() is ActivateResult.Activated)
        open("half-board", probe = "a")
        val oldA = center("a"); val oldB = center("b")
        assertTrue(config.resizePlacementHalfColumns("half-group", 0, 3, 1, 3) is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(config.activate() is ActivateResult.Activated)
        waitFor("half width reaches live geometry") { TestHooks.ime()?.let(TestHooks::currentSession)?.activeGroup?.columns == 20 }
        settle(); assertEquals(oldA.first, center("a").first, 1f); assertTrue(center("b").first > oldB.first + 1f)
        tap("b"); assertEquals("b", text())
        assertTrue(config.edit { w -> dev.mollikey.core.edit.CreationFlows.newKeyAt(w, "Joined",
            dev.mollikey.core.edit.KeyAction.TypeText("joined"), "half-group", 1, 0).first } is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(config.activate() is ActivateResult.Activated)
        waitFor("joined key is in the real IME") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "Joined") } != null }
        settle(); tap("Joined"); assertEquals("bjoined", text())
        assertTrue(config.undo() is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(config.undo() is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(config.activate() is ActivateResult.Activated)
        waitFor("both edits undo back to coarse geometry") { TestHooks.ime()?.let(TestHooks::currentSession)?.activeGroup?.columns == 10 }
        settle(); assertEquals(oldB.first, center("b").first, 1f)
        tap("a"); assertEquals("bjoineda", text())
    }

    @Test fun anIsolatedEnglishKeyChangesActualTypingAndOtherKeyboardsKeepTheirPeriod() {
        open("english")
        val ws = repo.config.draft().workspace!!
        val at = ws.groups.single { it.id == "latin" }.placements.first { it.buttonId == "period" }
        val isolated = repo.config.isolateKeyForKeyboard("english", "latin", at.row, at.column) as dev.mollikey.core.config.EditResult.Applied
        val id = isolated.createdId!!
        val edited = repo.config.edit { w ->
            val named = dev.mollikey.core.edit.Editing.setLabel(w, id, "Local period", "Local period")
            dev.mollikey.core.edit.KeyAction.setTap(named, id, dev.mollikey.core.edit.KeyAction.TypeText("x"))
        }
        assertTrue(edited is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        waitFor("the actual local key") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "Local period") } != null }
        settle(); tap("Local period"); assertEquals("x", text())
        repo.selectedKeyboardId = "arabic"
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        waitFor("the other keyboard") { TestHooks.ime()?.let(TestHooks::currentSession)?.keyboard?.id == "arabic" }
        settle(); tap("."); assertEquals("x.", text())
    }

    private fun multiTouchEvent(action: Int, points: List<Pair<Float, Float>>, downTime: Long): MotionEvent {
        val props = points.indices.map { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
        val coords = points.map { (x, y) -> MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f } }.toTypedArray()
        return MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, points.size, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun injectMulti(action: Int, points: List<Pair<Float, Float>>, downTime: Long) {
        val event = multiTouchEvent(action, points, downTime)
        try { assertTrue(ui.injectInputEvent(event, true)) } finally { event.recycle() }
    }

    /** Regression: overlapping touches (rollover) must type both keys, in order. */
    @Test fun overlappingTwoFingerTouchesTypeBothKeys() {
        open("english")
        val h = center("h"); val i = center("i"); val t = SystemClock.uptimeMillis(); val n = touchesFinished()
        injectMulti(MotionEvent.ACTION_DOWN, listOf(h), t); SystemClock.sleep(30)
        injectMulti(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(h, i), t); SystemClock.sleep(30)
        injectMulti(MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(h, i), t); SystemClock.sleep(30)
        // After the first finger lifts, the remaining finger is the only pointer (id 1).
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = i.first; y = i.second; pressure = 1f; size = 1f })
        val up = MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        assertTrue(ui.injectInputEvent(up, true)); up.recycle()
        awaitTouchHandled(n)
        assertEquals("hi", text())
    }

    @Test fun aPlainToolbarKeyAndASteppedGridKeyRollOverInPressOrder() {
        val base = Templates.workspace()
        val grid = Button("rollover-grid-key", presentation = Presentation("Grid rollover"),
            bindings = listOf(Binding(Trigger.TAP, "rollover-grid-tap"), Binding(Trigger.DRAG_STEP_RIGHT, "rollover-step")))
        val tool = Button("rollover-tool-key", presentation = Presentation("Toolbar rollover"),
            bindings = listOf(Binding(Trigger.TAP, "rollover-tool-tap")))
        val layout = Layout("rollover-layout", rows = 1, columns = 1)
        val group = Group("rollover-group", layoutId = layout.id, placements = listOf(Placement(grid.id, 0, 0)))
        val toolbar = Group("rollover-tools", layoutId = layout.id, placements = listOf(Placement(tool.id, 0, 0)))
        val fixture = base.copy(
            keyboards = base.keyboards + Keyboard("rollover-board", groupIds = listOf(group.id), toolbarGroupId = toolbar.id, barSteady = true),
            layouts = base.layouts + layout,
            groups = base.groups + group + toolbar,
            buttons = base.buttons + grid + tool,
            effects = base.effects + listOf(Effect.CommitText("rollover-grid-tap", "a"),
                Effect.CommitText("rollover-tool-tap", "b"), Effect.MoveCursor("rollover-step", CursorDirection.RIGHT)),
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(fixture)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("rollover-board", "Grid rollover")
        onHost { activity ->
            activity.editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(activity.editor)
        }
        waitFor("the editor declines suggestions and shows the actual toolbar key") {
            val service = TestHooks.ime()
            val inputType = service?.currentInputEditorInfo?.inputType ?: 0
            (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0 &&
                service?.let { TestHooks.candidateCenterOnScreen(it, "Toolbar rollover") } != null
        }
        settle()
        fun rollOver(toolbarFirst: Boolean, expected: String) {
            val a = center("Grid rollover")
            val b = TestHooks.candidateCenterOnScreen(TestHooks.ime()!!, "Toolbar rollover")!!
            val (first, second) = if (toolbarFirst) b to a else a to b
            val time = SystemClock.uptimeMillis()
            val secondPointer = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            var toolbarPressed = false
            var afterHandoff = ""
            injectMulti(MotionEvent.ACTION_DOWN, listOf(first), time)
            try {
                if (toolbarFirst) inst.runOnMainSync {
                    val root = TestHooks.ime()?.let(TestHooks::keyboardView)?.parent as? View
                    val matches = arrayListOf<View>()
                    root?.findViewsWithText(matches, "Toolbar rollover", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    toolbarPressed = matches.filterIsInstance<TextView>().singleOrNull()?.isPressed == true
                }
                injectMulti(MotionEvent.ACTION_POINTER_DOWN or secondPointer, listOf(first, second), time)
                awaitEditsApplied()
                afterHandoff = describeRolloverText(text())
                injectMulti(MotionEvent.ACTION_POINTER_UP or secondPointer, listOf(first, second), time)
            } finally {
                injectMulti(MotionEvent.ACTION_UP, listOf(first), time)
            }
            try {
                waitFor("each physical key types once and in press order") { text() == expected }
                if (toolbarFirst) assertTrue("The original down visibly pressed the toolbar chip", toolbarPressed)
            } catch (failure: AssertionError) {
                throw AssertionError("toolbarFirst=$toolbarFirst toolbarPressed=$toolbarPressed " +
                    "after handoff=$afterHandoff after releases=${describeRolloverText(text())} first=$first second=$second", failure)
            }
        }
        rollOver(toolbarFirst = false, expected = "ab")
        onHost { it.editor.setText("") }
        awaitEditsApplied()
        waitFor("the synthetic field is empty before the reverse sequence") { text().isEmpty() }
        settle()
        rollOver(toolbarFirst = true, expected = "ba")
    }

    @Test fun rolloverDoesNotCaptureAKeyFromTheOutgoingGrid() {
        val base = Templates.workspace()
        val layout = Layout("rollover-switch-layout", rows = 1, columns = 3)
        val oldKey = Button("rollover-old-key", presentation = Presentation("Outgoing key"), bindings = listOf(
            Binding(Trigger.TAP, "rollover-old-tap"), Binding(Trigger.DRAG_STEP_RIGHT, "rollover-old-step")))
        val newKey = Button("rollover-new-key", presentation = Presentation("Incoming key"),
            bindings = listOf(Binding(Trigger.TAP, "rollover-new-tap")))
        val stepKey = Button("rollover-step-key", presentation = Presentation("Incoming step key"),
            bindings = listOf(Binding(Trigger.DRAG_STEP_RIGHT, "rollover-new-step", 12f)))
        val switch = Button("rollover-switch-key", presentation = Presentation("Switch group"),
            bindings = listOf(Binding(Trigger.TAP, "rollover-navigate")))
        val back = Button("rollover-return-key", presentation = Presentation("Return to first group"),
            bindings = listOf(Binding(Trigger.TAP, "rollover-return")))
        val first = Group("rollover-first", layoutId = layout.id, placements = listOf(Placement(oldKey.id, 0, 0)))
        val second = Group("rollover-second", layoutId = layout.id,
            placements = listOf(Placement(newKey.id, 0, 0), Placement(stepKey.id, 0, 1), Placement(back.id, 0, 2)))
        val tools = Group("rollover-switch-tools", layoutId = layout.id, placements = listOf(Placement(switch.id, 0, 0)))
        val keyboard = Keyboard("rollover-switch-board", groupIds = listOf(first.id, second.id),
            toolbarGroupId = tools.id, barSteady = true)
        val fixture = base.copy(keyboards = base.keyboards + keyboard, layouts = base.layouts + layout,
            groups = base.groups + listOf(first, second, tools), buttons = base.buttons + listOf(oldKey, newKey, stepKey, switch, back),
            effects = base.effects + listOf(Effect.CommitText("rollover-old-tap", "x"),
                Effect.CommitText("rollover-old-step", "z"), Effect.CommitText("rollover-new-tap", "y"),
                Effect.CommitText("rollover-new-step", "k"),
                Effect.Navigate("rollover-navigate", second.id), Effect.NavigateHome("rollover-return")))
        openToolbarFixture(fixture, keyboard.id, "Outgoing key", "Switch group")

        inst.runOnMainSync {
            val service = checkNotNull(TestHooks.ime())
            val view = TestHooks.keyboardView(service)!!
            val root = view.parent as View
            val location = IntArray(2).also(root::getLocationOnScreen)
            fun local(point: Pair<Float, Float>) = (point.first - location[0]) to (point.second - location[1])
            val toolbar = local(TestHooks.candidateCenterOnScreen(service, "Switch group")!!)
            val outgoing = local(TestHooks.keyCenterOnScreen(service, "Outgoing key")!!)
            val down = SystemClock.uptimeMillis()
            val pointer = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            fun dispatch(action: Int, points: List<Pair<Float, Float>>) {
                val event = multiTouchEvent(action, points, down)
                try { assertTrue(root.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            dispatch(MotionEvent.ACTION_DOWN, listOf(toolbar))
            // Keep both touches in the same UI turn so capture happens before the requested layout pass.
            dispatch(MotionEvent.ACTION_POINTER_DOWN or pointer, listOf(toolbar, outgoing))
            assertEquals(second.id, TestHooks.currentSession(service)!!.activeGroup.id)
            dispatch(MotionEvent.ACTION_POINTER_UP or pointer, listOf(toolbar, outgoing))
            dispatch(MotionEvent.ACTION_UP, listOf(toolbar))
        }
        awaitEditsApplied()
        assertEquals("No key from the outgoing grid is applied after the group switch", "", text())
        probeKey = "Incoming key"
        settle()
        tap("Incoming key")
        assertEquals("y", text())

        val firstFinger = center("Incoming key")
        val secondFinger = center("Incoming step key")
        val density = TestHooks.keyboardView(TestHooks.ime()!!)!!.resources.displayMetrics.density
        val moved = (secondFinger.first + 26f * density) to secondFinger.second
        val time = SystemClock.uptimeMillis()
        val pointer = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        injectMulti(MotionEvent.ACTION_DOWN, listOf(firstFinger), time)
        try {
            injectMulti(MotionEvent.ACTION_POINTER_DOWN or pointer, listOf(firstFinger, secondFinger), time)
            injectMulti(MotionEvent.ACTION_MOVE, listOf(firstFinger, moved), time)
            waitFor("the second finger steps twice on the same grid before release") { text() == "yykk" }
            injectMulti(MotionEvent.ACTION_POINTER_UP or pointer, listOf(firstFinger, moved), time)
        } finally {
            injectMulti(MotionEvent.ACTION_UP, listOf(firstFinger), time)
        }
        awaitEditsApplied()
        assertEquals("yykk", text())
    }

    @Test fun aVerticalSteppedToolKeepsItsDiagonalDragAndLeavesTheToolbarPageable() {
        val base = Templates.workspace()
        val gridLayout = Layout("vertical-tool-grid", rows = 1, columns = 1)
        val stripLayout = Layout("vertical-tool-strip", rows = 1, columns = 12)
        val gridKey = Button("vertical-grid-key", presentation = Presentation("Grid letter"),
            bindings = listOf(Binding(Trigger.TAP, "vertical-grid-tap")))
        val dragKey = Button("vertical-drag-key", presentation = Presentation("Vertical step"),
            bindings = listOf(Binding(Trigger.DRAG_STEP_DOWN, "vertical-step", 15f)))
        val fillers = (1..11).map { index ->
            Button("vertical-filler-$index", presentation = Presentation("Other tool $index"),
                bindings = listOf(Binding(Trigger.TAP, "vertical-grid-tap")))
        }
        val group = Group("vertical-tool-content", layoutId = gridLayout.id, placements = listOf(Placement(gridKey.id, 0, 0)))
        val tools = Group("vertical-tool-list", layoutId = stripLayout.id,
            placements = (listOf(dragKey) + fillers).mapIndexed { column, button -> Placement(button.id, 0, column) })
        val keyboard = Keyboard("vertical-tool-board", groupIds = listOf(group.id), toolbarGroupId = tools.id, barSteady = true)
        val fixture = base.copy(keyboards = base.keyboards + keyboard, layouts = base.layouts + listOf(gridLayout, stripLayout),
            groups = base.groups + listOf(group, tools), buttons = base.buttons + gridKey + dragKey + fillers,
            effects = base.effects + listOf(Effect.CommitText("vertical-grid-tap", "g"), Effect.CommitText("vertical-step", "v")))
        openToolbarFixture(fixture, keyboard.id, "Grid letter", "Vertical step")

        val toolbar = checkNotNull(TestHooks.candidateCenterOnScreen(TestHooks.ime()!!, "Vertical step"))
        val time = SystemClock.uptimeMillis()
        var density = 0f
        var scrollSlop = 0
        var scroll: android.widget.HorizontalScrollView? = null
        inst.runOnMainSync {
            val root = TestHooks.keyboardView(TestHooks.ime()!!)!!.parent as View
            val views = arrayListOf<View>()
            root.findViewsWithText(views, "Vertical step", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            val chip = views.filterIsInstance<TextView>().single()
            density = chip.resources.displayMetrics.density
            scrollSlop = android.view.ViewConfiguration.get(chip.context).scaledTouchSlop
            scroll = (chip.parent as View).parent as android.widget.HorizontalScrollView
            assertTrue("The toolbar overflows", scroll.canScrollHorizontally(1))
        }
        val (x, y) = toolbar
        val endX = x + maxOf(10f * density, scrollSlop + density)
        val endY = y + 35f * density
        assertTrue(endX - x < endY - y)
        inject(MotionEvent.ACTION_DOWN, x, y, time)
        try {
            inject(MotionEvent.ACTION_MOVE, endX, endY, time)
            awaitEditsApplied()
            waitFor("two vertical steps before release", 3000) { text() == "vv" }
        } finally {
            inject(MotionEvent.ACTION_UP, endX, endY, time)
        }
        awaitEditsApplied()
        assertEquals("vv", text())
        withImeWindowAccess { tapImeControl("Scroll toolbar right") }
        val scrollingStrip = checkNotNull(scroll)
        waitFor("the overflowing toolbar pages after the drag", 3000) { scrollingStrip.scrollX > 0 }
    }

    private fun openToolbarFixture(fixture: Workspace, keyboard: String, gridProbe: String, toolProbe: String) {
        assertTrue(repo.config.saveDraftJson(Codec.encode(fixture)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        open(keyboard, gridProbe)
        onHost { activity ->
            activity.editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(activity.editor)
        }
        waitFor("the editor declines suggestions and shows the toolbar tool") {
            val service = TestHooks.ime()
            val inputType = service?.currentInputEditorInfo?.inputType ?: 0
            (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0 && service?.let { TestHooks.candidateCenterOnScreen(it, toolProbe) } != null
        }
        settle()
    }

    private fun describeRolloverText(value: String): String = when (value) {
        "" -> "empty"
        "a" -> "grid tap only"
        "b" -> "toolbar tap only"
        "ab" -> "grid then toolbar"
        "ba" -> "toolbar then grid"
        else -> "unexpected synthetic output of length ${value.length}"
    }

    /** Expanded targets must work for both halves of a real touch gesture, including the keyboard's padding. */
    @Test fun gapAndPaddingTapsTypeAndLeavingTheTouchTargetCancels() {
        open("english")
        var q = android.graphics.RectF(); var w = android.graphics.RectF(); var a = android.graphics.RectF()
        val location = IntArray(2)
        inst.runOnMainSync {
            val service = TestHooks.ime()!!
            q = TestHooks.keyBounds(service, "q")!!; w = TestHooks.keyBounds(service, "w")!!; a = TestHooks.keyBounds(service, "a")!!
            TestHooks.keyboardView(service)!!.getLocationOnScreen(location)
        }
        assertTrue(w.left > q.right); assertTrue(a.top > q.bottom); assertTrue(q.left > 0); assertTrue(q.top > 0)
        val points = listOf(
            q.right + (w.left - q.right) / 4 to q.centerY(),
            q.centerX() to q.bottom + (a.top - q.bottom) / 4,
            q.left / 2 to q.centerY(),
            q.centerX() to q.top / 2,
        )
        val accessibleTarget = android.graphics.Rect()
        a11yNodes().single { it.second.contentDescription?.toString() == "q" }.second.getBoundsInScreen(accessibleTarget)
        for ((x, y) in points) assertTrue("accessibility includes the key's usable gap/padding target",
            accessibleTarget.contains((location[0] + x).toInt(), (location[1] + y).toInt()))
        for ((x, y) in points) {
            val time = SystemClock.uptimeMillis(); val count = touchesFinished()
            inject(MotionEvent.ACTION_DOWN, location[0] + x, location[1] + y, time)
            inject(MotionEvent.ACTION_UP, location[0] + x, location[1] + y, time)
            awaitTouchHandled(count)
        }
        assertEquals("every stationary gap/padding press committed its nearest key", "qqqq", text())
        val time = SystemClock.uptimeMillis(); val count = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, location[0] + q.centerX(), location[1] + q.centerY(), time)
        inject(MotionEvent.ACTION_UP, location[0] + w.centerX(), location[1] + w.centerY(), time)
        awaitTouchHandled(count)
        assertEquals("releasing outside the original touch target cancels", "qqqq", text())
    }

    /** Delete with a selection removes the selection (selection is tracked from onUpdateSelection, not read as text). */
    @Test fun deleteRemovesSelection() {
        open("english")
        type("hello")
        scenario.onActivity { it.editor.setSelection(1, 4) }
        awaitImeSelection(1, 4)
        tap("⌫")
        assertEquals("ho", text())
    }

    private fun a11yNodes(): List<Pair<Int, androidx.core.view.accessibility.AccessibilityNodeInfoCompat>> {
        var out = emptyList<Pair<Int, androidx.core.view.accessibility.AccessibilityNodeInfoCompat>>()
        inst.runOnMainSync {
            val view = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val provider = androidx.core.view.ViewCompat.getAccessibilityDelegate(view)!!.getAccessibilityNodeProvider(view)!!
            val host = provider.createAccessibilityNodeInfo(android.view.View.NO_ID)!!
            // ExploreByTouchHelper exposes the keys as virtual children with ids 0..n-1.
            out = (0 until host.childCount).mapNotNull { id -> provider.createAccessibilityNodeInfo(id)?.let { id to it } }
        }
        return out
    }

    private fun a11yAction(label: String, action: Int) {
        var ok = false
        inst.runOnMainSync {
            val view = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val provider = androidx.core.view.ViewCompat.getAccessibilityDelegate(view)!!.getAccessibilityNodeProvider(view)!!
            val host = provider.createAccessibilityNodeInfo(android.view.View.NO_ID)!!
            val id = (0 until host.childCount).firstOrNull { provider.createAccessibilityNodeInfo(it)?.contentDescription?.toString() == label }
            ok = id != null && provider.performAction(id, action, null)
        }
        assertTrue("accessibility action on '$label'", ok); inst.waitForIdleSync()   // performAction runs synchronously on the main thread
    }

    /** A11Y-001: every key is a labelled virtual view with a click action and a usable target size. */
    @Test fun everyKeyIsExposedToAccessibilityServices() {
        for (kb in listOf("english", "communication", "korean")) {
            if (::scenario.isInitialized) scenario.close()
            open(kb)
            val nodes = a11yNodes()
            assertTrue("$kb has keys", nodes.size > 10)
            val density = ctx.resources.displayMetrics.density
            for ((id, n) in nodes) {
                val r = android.graphics.Rect(); n.getBoundsInScreen(r)
                assertTrue("$kb key $id has a label", !n.contentDescription.isNullOrBlank())
                assertTrue("$kb key '${n.contentDescription}' is clickable", n.actionList.any { it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK })
                assertTrue("$kb key '${n.contentDescription}' is at least 32dp (${r.width() / density}x${r.height() / density})",
                    r.width() >= 32 * density && r.height() >= 32 * density)
            }
        }
    }

    /** A11Y-001/002: typing and popup alternatives work through accessibility actions alone (no touch gestures). */
    @Test fun typingThroughAccessibilityActionsIncludingPopup() {
        open("french")
        a11yAction("b", android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        a11yAction("e", android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK)
        a11yAction("é", android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        assertEquals("bé", text())
    }

    @Test fun deletionKeepsJoinersWithTheirBaseWithoutConsumingAdjacentLetters() {
        val fixtures = listOf(
            "letters" to "a\u200Db", "ZWJ" to "a\u200D", "ZWNJ" to "a\u200C",
            "Indic" to "\u0915\u094D\u0937", "Prepend" to "\u0600A",
            "Long marks" to ("a" + "\u0308".repeat(40)),
            "Long join" to ("👩" + "\u0308".repeat(40) + "\u200D💻"),
            "Long Indic" to ("\u0915\u094D" + "\u0308".repeat(40) + "\u0937"),
        )
        val effects = fixtures.mapIndexed { i, (_, value) -> Effect.CommitText("cluster-fx-$i", value) }
        val buttons = fixtures.mapIndexed { i, (label, _) -> Button("cluster-key-$i", presentation = Presentation(text = label),
            bindings = listOf(Binding(Trigger.TAP, effects[i].id))) }
        assertTrue(repo.config.edit { w -> w.copy(
            effects = w.effects + effects, buttons = w.buttons + buttons,
            layouts = w.layouts + Layout("cluster-grid", 3, 3),
            groups = w.groups + Group("cluster-group", layoutId = "cluster-grid",
                placements = buttons.mapIndexed { i, b -> Placement(b.id, i / 3, i % 3) } + Placement("delete", 2, 2)),
            keyboards = w.keyboards + Keyboard("cluster-board", groupIds = listOf("cluster-group")),
        ) } is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("cluster-board")
        tap("letters"); assertEquals("a\u200Db", text())
        tap("⌫"); assertEquals("The adjacent letter is deleted on its own", "a\u200D", text())
        tap("⌫"); assertEquals("The remaining base and joiner delete together", "", text())
        for ((label, value) in fixtures.drop(1)) {
            tap(label); assertEquals(value, text())
            tap("⌫"); assertEquals("One real Delete tap removes the $label cluster", "", text())
        }
        onHost {
            it.editor.setText("🇦".repeat(17)); it.editor.setSelection(it.editor.length())
            // This prefill replaces text outside the IME; notify it explicitly on legacy editors too.
            (it.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .restartInput(it.editor)
        }
        waitFor("the long flag-run cursor") { TestHooks.ime()?.let(TestHooks::selection) == (34 to 34) }
        settle(); tap("⌫")
        assertEquals("An odd regional indicator is removed alone despite the initial 32-unit window", "🇦".repeat(16), text())
        repeat(8) { tap("⌫") }; assertEquals("", text())
    }

    @Test fun emojiDeleteRemovesWholeGrapheme() {
        open("english")
        tap("☺"); tap("👩‍💻"); tap("👍🏽"); tap("⌫")
        assertEquals("👩‍💻", text())
    }

    @Test fun pinyinComposesAndSpaceConfirms() {
        open("chinese-pinyin")
        type("nihao"); tap("space")
        assertEquals("你好", text())
    }

    private fun tapStrip(label: String) {
        var at: Pair<Float, Float>? = null
        // The strip may still be updating (a later answer for the same word): tap only once it has stayed put.
        var last: Pair<Float, Float>? = null
        waitFor("'$label' in the strip, settled", 5000) {
            at = TestHooks.candidateCenterOnScreen(TestHooks.ime()!!, label)
            val settled = at != null && at == last
            last = at; if (!settled) SystemClock.sleep(150)
            settled
        }
        val t = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, at!!.first, at!!.second, t); SystemClock.sleep(40); inject(MotionEvent.ACTION_UP, at!!.first, at!!.second, t)
        awaitEditsApplied()
    }

    /** D48: the person's own phrases are offered as they type; a tap completes the word with the proposal's own edit. */
    @Test fun yourOwnPhrasesAreSuggestedAndATapCompletesThem() {
        open("english")
        assertTrue("the strip is shown in a plain text field", TestHooks.stripShown(TestHooks.ime()!!))
        type("pl")
        waitFor("the phrase offered", 5000) { "please help me" in TestHooks.strip(TestHooks.ime()!!) }
        tapStrip("please help me")
        waitFor("the word completed with the phrase", 5000) { text() == "please help me " }
        waitFor("the strip emptied once the proposal was used", 5000) { TestHooks.strip(TestHooks.ime()!!).isEmpty() }
    }

    /**
     * D48/D50: no Bridge in a sensitive field: nothing is proposed for what is typed, and no copies are offered. The
     * toolbar may show (undo, paste are the app's to allow), but voice typing is off there (SEC-002).
     */
    @UsesDeviceClipboard
    @Test fun aPasswordFieldGetsNoSuggestions() {
        repo.clipboardChips = true
        open("english")
        setClip("not here")
        focusAndWait { it.password }
        type("pl")
        SystemClock.sleep(800)
        assertEquals("no proposals", emptyList<String>(), TestHooks.strip(TestHooks.ime()!!))
        assertTrue("no copies: ${bar()}", bar().none { it.contains("not here") })
        var voiceOff = false
        inst.runOnMainSync { voiceOff = !TestHooks.currentSession(TestHooks.ime()!!)!!.isAvailable(dev.mollikey.core.model.Effect.VoiceInput("v")) }
        assertTrue("voice typing is off in a password field", voiceOff)
    }

    /** D80: a password manager's chip shows first in the bar; a tap fills the field, and Android does the filling. */
    @Test fun autofillChipsShowInTheBarAndATapFillsTheField() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        val before = shell("settings get secure autofill_service").trim()
        shell("settings put secure autofill_service ${ctx.packageName}/.TestAutofillService")
        try {
            open("english")
            focusAndWait { it.second }   // a field entered with the service set: Android asks it, then hands the chips to the keyboard
            waitFor("an autofill chip in the bar") { TestHooks.autofillChipsShown(TestHooks.ime()!!) > 0 }   // checked on the main thread
            var at: Pair<Float, Float>? = null
            waitFor("the chip laid out") { at = TestHooks.autofillChipCenter(TestHooks.ime()!!); at != null }
            val t = SystemClock.uptimeMillis()
            inject(MotionEvent.ACTION_DOWN, at!!.first, at!!.second, t); SystemClock.sleep(40); inject(MotionEvent.ACTION_UP, at!!.first, at!!.second, t)
            waitFor("the field filled") { var text = ""; scenario.onActivity { text = it.second.text.toString() }; text == TestAutofillService.VALUE }
        } finally {
            shell(if (before.isEmpty() || before == "null") "settings delete secure autofill_service" else "settings put secure autofill_service $before")
        }
    }

    /** D66, D77: the key preview (on by default) shows a pressed letter magnified while held; off when turned off; never in a password field. */
    @Test fun theKeyPreviewShowsThePressedLetterButNeverInAPasswordField() {
        open("english")
        fun shown(): String? { var p: String? = null; inst.runOnMainSync { p = TestHooks.previewShown(TestHooks.keyboardView(TestHooks.ime()!!)!!) }; return p }
        fun previewWhileHolding(label: String): String? {
            val (x, y) = center(label); val t = SystemClock.uptimeMillis(); val n = touchesFinished()
            inject(MotionEvent.ACTION_DOWN, x, y, t); SystemClock.sleep(150)
            val p = shown()
            inject(MotionEvent.ACTION_UP, x, y, t); awaitTouchHandled(n)
            return p
        }
        assertEquals("on by default (D77): the pressed letter, magnified", "q", previewWhileHolding("q"))
        assertNull("gone once released", shown())
        assertTrue(repo.config.setAppKeyPreview(false) is dev.mollikey.core.config.EditResult.Applied)
        activateAndAwaitReload()
        assertNull("turned off", previewWhileHolding("q"))
        assertTrue(repo.config.setAppKeyPreview(null) is dev.mollikey.core.config.EditResult.Applied)
        activateAndAwaitReload()
        focusAndWait { it.password }
        assertNull("never in a password field", previewWhileHolding("w"))
    }

    /** D67: with the app's setting on, a field that asks for sentence capitals starts with a capital, then lower case. */
    @Test fun autoCapitalisationStartsASentenceWithACapital() {
        open("english")
        assertTrue(repo.config.setAppAutoCapitalize(true) is dev.mollikey.core.config.EditResult.Applied)
        activateAndAwaitReload()
        onHost { it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        focusAndWait { it.second }
        waitFor("the keys show capitals at the start", 5000) { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "H") } != null }
        tap("H"); tap("i")
        var typed = ""; onHost { typed = it.second.text.toString() }
        assertEquals("Hi", typed)
    }

    private fun withImeWindowAccess(block: () -> Unit) {
        val info = ui.serviceInfo
        val before = info.flags
        try {
            info.flags = before or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ui.serviceInfo = info
            block()
        } finally { info.flags = before; ui.serviceInfo = info }
    }

    /** Read only MolliKey's controlled IME window, never other apps' accessibility text. */
    private fun findImeNode(matches: (android.view.accessibility.AccessibilityNodeInfo) -> Boolean): android.view.accessibility.AccessibilityNodeInfo? {
        fun find(node: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
            // Older accessibility caches can retain a detached panel. Query its current view before traversing.
            if (!node.refresh()) return null
            if (node.isVisibleToUser && node.packageName?.toString() == ctx.packageName && matches(node)) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { find(it)?.let { found -> return found } }
            return null
        }
        return ui.windows.asSequence().filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .mapNotNull { it.root }.firstNotNullOfOrNull(::find)
    }

    private fun seeImeText(value: String) = waitFor("the controlled IME help readout", 10000) {
        findImeNode { it.text?.toString() == value } != null
    }

    private fun tapImeControl(description: String) {
        var node: android.view.accessibility.AccessibilityNodeInfo? = null
        waitFor("the named IME control [$description]", 10000) {
            node = findImeNode { it.isClickable && it.contentDescription?.toString() == description }; node != null
        }
        val bounds = android.graphics.Rect().also { node!!.getBoundsInScreen(it) }
        assertFalse(bounds.isEmpty)
        val time = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), time)
        SystemClock.sleep(40)
        inject(MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY(), time)
        inst.waitForIdleSync()
    }

    @Test fun typingHelpNamesPendingCapitalsAndRecoversTheNextKey() = withImeWindowAccess {
        open("english")
        assertTrue(repo.config.setAppAutoCapitalize(true) is dev.mollikey.core.config.EditResult.Applied)
        activateAndAwaitReload()
        onHost { it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        focusAndWait { it.second }
        waitFor("automatic upper-case keys") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "A") } != null }
        tapStrip("More"); tapImeControl(ctx.getString(R.string.typing_help))
        seeImeText("Capitals at sentence start")
        seeImeText(ctx.getString(R.string.typing_help_counts, 1, 0))
        val undoName = ctx.getString(R.string.undo_typing_help, "Capitals at sentence start")
        val target = android.graphics.Rect().also { bounds ->
            findImeNode { it.isClickable && it.contentDescription?.toString() == undoName }!!.getBoundsInScreen(bounds)
        }
        val viewport = android.graphics.Rect().also { bounds ->
            findImeNode { it.className?.toString() == android.widget.ScrollView::class.java.name }!!.getBoundsInScreen(bounds)
        }
        assertTrue("the whole recovery control fits in the visible help viewport", viewport.contains(target))
        assertTrue("recovery has a visible 48 dp target", target.height() / ctx.resources.displayMetrics.density >= 47.5f)
        val proof = java.io.File(ctx.filesDir, "tour/17-capitals-help.png").also { it.parentFile!!.mkdirs() }
        ui.takeScreenshot()?.let { bitmap -> try {
            proof.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() } }
        tapImeControl(undoName)
        waitFor("recovery restores lower-case keys") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "a") } != null }
        settle(); tap("a")
        var typed = ""; onHost { typed = it.second.text.toString() }; assertEquals("a", typed)
        tapStrip("More"); tapImeControl(ctx.getString(R.string.typing_help))
        seeImeText(ctx.getString(R.string.typing_help_counts, 1, 1))
        assertNull(findImeNode { it.contentDescription?.toString()?.startsWith("Undo Capitals") == true })
        tapImeControl("Back to the keys"); settle(); tap("b")
        onHost { typed = it.second.text.toString() }; assertEquals("ab", typed)
    }

    @Test fun passwordRestartClosesTypingHelpAndInvalidatesPendingRecovery() = withImeWindowAccess {
        open("english")
        assertTrue(repo.config.setAppAutoCapitalize(true) is dev.mollikey.core.config.EditResult.Applied)
        activateAndAwaitReload()
        onHost { it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        focusAndWait { it.second }
        tapStrip("More"); tapImeControl(ctx.getString(R.string.typing_help))
        seeImeText(ctx.getString(R.string.typing_help_counts, 1, 0))
        onHost {
            it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            it.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(it.second)
        }
        waitFor("password restart closes the old help panel") {
            TestHooks.ime()?.let(TestHooks::toolsPanel) == null && TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "a") } != null
        }
        assertNull(findImeNode { it.contentDescription?.toString()?.startsWith("Undo Capitals") == true })
        settle(); tap("a")
        var typed = ""; onHost { typed = it.second.text.toString() }; assertEquals("a", typed)
    }

    @Test fun closingTypingHelpRejectsItsDetachedRecoveryCallback() = withImeWindowAccess {
        open("english")
        assertTrue(repo.config.setAppAutoCapitalize(true) is dev.mollikey.core.config.EditResult.Applied)
        activateAndAwaitReload()
        onHost { it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        focusAndWait { it.second }
        tapStrip("More"); tapImeControl(ctx.getString(R.string.typing_help))
        seeImeText(ctx.getString(R.string.typing_help_counts, 1, 0))
        val undoName = ctx.getString(R.string.undo_typing_help, "Capitals at sentence start")
        lateinit var oldAction: android.view.View
        inst.runOnMainSync {
            fun find(view: android.view.View): android.view.View? {
                if (view.isClickable && view.contentDescription?.toString() == undoName) return view
                if (view is android.view.ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
                return null
            }
            val root = (TestHooks.keyboardView(TestHooks.ime()!!) as android.view.View).parent as android.view.ViewGroup
            oldAction = find(root)!!
        }
        tapImeControl("Back to the keys")
        assertFalse(oldAction.isAttachedToWindow)
        // Exercise the production listener retained by an obsolete view, with its session otherwise unchanged.
        inst.runOnMainSync { oldAction.performClick() }
        tapStrip("More"); tapImeControl(ctx.getString(R.string.typing_help))
        seeImeText("Capitals at sentence start")
        assertNotNull("a detached view must not consume the pending state", findImeNode {
            it.text?.toString() == ctx.getString(R.string.typing_help_counts, 1, 0)
        })
        tapImeControl("Back to the keys"); settle(); tap("A")
        var typed = ""; onHost { typed = it.second.text.toString() }; assertEquals("A", typed)
    }

    @Test fun editingTheBarReinitializesCapitalsAndHelpUsesTheCurrentSession() = withImeWindowAccess {
        open("english")
        assertTrue(repo.config.setAppAutoCapitalize(true) is dev.mollikey.core.config.EditResult.Applied)
        activateAndAwaitReload()
        onHost { it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        focusAndWait { it.second }
        tapStrip("More"); tapImeControl("Choose the bar's tools")
        tapImeControl("Select all, not in the bar")
        waitFor("the bar edit has finished", 15000) {
            findImeNode { it.isEnabled && it.contentDescription?.toString() == "Select all, in the bar" } != null
        }
        tapImeControl("Done choosing tools"); tapImeControl(ctx.getString(R.string.typing_help))
        seeImeText("Capitals at sentence start")
        assertNotNull("the new runtime must apply capitals in the still-empty eligible field", findImeNode {
            it.text?.toString() == ctx.getString(R.string.typing_help_counts, 1, 0)
        })
        tapImeControl(ctx.getString(R.string.undo_typing_help, "Capitals at sentence start"))
        settle(); tap("a")
        var typed = ""; onHost { typed = it.second.text.toString() }; assertEquals("a", typed)
    }

    @Test fun restartingTheSameFieldAsAPasswordRemovesAutomaticCapitals() {
        open("english")
        assertTrue(repo.config.setAppAutoCapitalize(true) is dev.mollikey.core.config.EditResult.Applied)
        activateAndAwaitReload()
        onHost { it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        focusAndWait { it.second }
        waitFor("automatic capital", 5000) { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "A") } != null }
        onHost {
            it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            (it.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).restartInput(it.second)
        }
        waitFor("password uses unshifted keys", 5000) { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "a") } != null }
        tap("a")
        var typed = ""; onHost { typed = it.second.text.toString() }
        assertEquals("a", typed)
    }

    @Test fun dictionaryInstallUndoAndRedoReachTheRunningPinyinKeyboard() {
        open("chinese-pinyin")
        val id = "org.example.history-dictionary"
        val bytes = dev.mollikey.core.edit.PackArchive.write(id, "History dictionary", 1, "CC0-1.0", null,
            Workspace(), lexicons = mapOf("pinyin" to "xiongmao\t熊猫\t99\n"))
        try {
            assertTrue(repo.installPack(bytes) is dev.mollikey.core.config.PackResult.Installed)
            waitFor("installed dictionary loaded") { dev.mollikey.core.language.PinyinLexicon.current().exact("xiongmao").contains("熊猫") }
            type("xiongmao"); tap("space")
            assertEquals("熊猫", text())
            assertTrue(repo.config.undo() is dev.mollikey.core.config.EditResult.Applied)
            waitFor("undo unloaded the dictionary") { dev.mollikey.core.language.PinyinLexicon.current().exact("xiongmao").isEmpty() }
            assertTrue(repo.config.redo() is dev.mollikey.core.config.EditResult.Applied)
            waitFor("redo restored the dictionary bytes") { dev.mollikey.core.language.PinyinLexicon.current().exact("xiongmao").contains("熊猫") }
            type("xiongmao"); tap("space")
            assertEquals("熊猫熊猫", text())
        } finally { repo.removePack(id) }
    }

    /** D63: a password field types letters as they are, even on a converting keyboard: no composition, no candidates. */
    @Test fun aPasswordFieldOnPinyinTypesLettersDirectly() {
        open("chinese-pinyin")
        focusAndWait { it.password }
        type("nihao")
        var typed = ""; var candidates = listOf("?")
        onHost { typed = it.password.text.toString() }
        inst.runOnMainSync { candidates = TestHooks.currentSession(TestHooks.ime()!!)!!.engine.candidates }
        assertEquals("the letters as typed", "nihao", typed)
        assertEquals("no candidates made from a password", emptyList<String>(), candidates)
        assertEquals("nothing in the strip", emptyList<String>(), TestHooks.strip(TestHooks.ime()!!))
    }

    /** D48: while Pinyin composes, its candidates own the strip; a phrase suggestion for the same letters never shows. */
    @Test fun aCompositionOwnsTheStrip() {
        open("chinese-pinyin")
        type("n")   // "n" would also complete the phrase "No" if phrase suggestions leaked into a composition
        waitFor("Pinyin candidates", 5000) { TestHooks.strip(TestHooks.ime()!!).isNotEmpty() }
        val strip = TestHooks.strip(TestHooks.ime()!!)
        var engine = emptyList<String>()
        inst.runOnMainSync { engine = TestHooks.currentSession(TestHooks.ime()!!)!!.engine.candidates }
        assertEquals("exactly the input method's own candidates", engine, strip)
        assertTrue("no phrase suggestion: $strip", "no" !in strip && "No" !in strip)
        type("i")
        tap("space")
        waitFor("composed and committed", 5000) { text().isNotEmpty() && text().none { c -> c in 'a'..'z' } }
    }

    @Test fun aReconditionedVariantRequiresBothStatesInTheRealIme() {
        val base = Templates.workspace()
        val old = listOf(StateCondition("mode", "on"), StateCondition("tone", "quiet"))
        val board = base.copy(
            states = base.states + listOf(StateDef("mode", listOf("off", "on"), "off"), StateDef("tone", listOf("quiet", "loud"), "quiet")),
            effects = base.effects + listOf(Effect.CommitText("condition-base", "x"), Effect.CommitText("condition-tap", "v"),
                Effect.ToggleState("condition-mode", "mode"), Effect.ToggleState("condition-tone", "tone")),
            buttons = base.buttons + listOf(
                Button("condition-key", presentation = Presentation(text = "x"), bindings = listOf(Binding(Trigger.TAP, "condition-base")),
                    stateVariants = listOf(StateVariant(old.first(), old.drop(1), presentation = Presentation(text = "V"), bindings = listOf(Binding(Trigger.TAP, "condition-tap"))))),
                Button("condition-mode", presentation = Presentation(text = "Mode"), bindings = listOf(Binding(Trigger.TAP, "condition-mode"))),
                Button("condition-tone", presentation = Presentation(text = "Tone"), bindings = listOf(Binding(Trigger.TAP, "condition-tone")))),
            layouts = base.layouts + Layout("condition-grid", 1, 4),
            groups = base.groups + Group("condition-group", "Conditional keys", "condition-grid",
                listOf(Placement("condition-key", 0, 0), Placement("condition-mode", 0, 1), Placement("condition-tone", 0, 2), Placement("delete", 0, 3))),
            keyboards = base.keyboards + Keyboard("condition-board", "Conditions board", listOf("condition-group"), stateIds = listOf("mode", "tone")),
        )
        repo.config.saveDraftJson(Codec.encode(board))
        assertTrue(repo.config.setVariantConditions("condition-key", old, listOf(StateCondition("mode", "on"), StateCondition("tone", "loud")))
            is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("condition-board")
        tap("x"); tap("Mode"); tap("x"); tap("Tone"); tap("V"); tap("Mode"); tap("x")
        waitFor("only both conditions use the variant's actual commit") { text() == "xxvx" }
        assertTrue(repo.config.undo() is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        waitFor("Undo reloads the original condition face") {
            val session = TestHooks.currentSession(TestHooks.ime()!!)!!
            session.keyboard.id == "condition-board" && session.state.values["mode"] == "off" &&
                session.state.values["tone"] == "quiet" && session.activeGroup.keys.firstOrNull { it.buttonId == "condition-key" }
                    ?.variants?.singleOrNull()?.andWhen == listOf(StateCondition("tone", "quiet")) &&
                TestHooks.keyCenterOnScreen(TestHooks.ime()!!, "x") != null
        }
        settle(); tap("Mode"); tap("V")
        waitFor("Undo restores the quiet-tone variant's action") { text() == "xxvxv" }
    }

    @Test fun matchingStateStylesRenderTogetherInTheRealIme() {
        val base = Templates.workspace()
        val plain = 0x304050
        val fill = 0x276641
        val border = 0xE9A62D
        val ws = base.copy(
            states = base.states + listOf(StateDef("fill", listOf("off", "on"), "off"), StateDef("rim", listOf("off", "on"), "off")),
            effects = base.effects + listOf(Effect.CommitText("style-type", "x"),
                Effect.ToggleState("style-fill", "fill"), Effect.ToggleState("style-rim", "rim")),
            buttons = base.buttons + listOf(
                Button("style-key", presentation = Presentation(text = "x"), bindings = listOf(Binding(Trigger.TAP, "style-type")),
                    styleOverride = StyleProperties(background = "#FF304050", borderWidthDp = 0f)),
                Button("style-fill", presentation = Presentation(text = "Fill"), bindings = listOf(Binding(Trigger.TAP, "style-fill"))),
                Button("style-rim", presentation = Presentation(text = "Rim"), bindings = listOf(Binding(Trigger.TAP, "style-rim")))),
            layouts = base.layouts + Layout("style-grid", 1, 4),
            groups = base.groups + Group("style-group", "Style states", "style-grid",
                listOf(Placement("style-key", 0, 0), Placement("style-fill", 0, 1), Placement("style-rim", 0, 2), Placement("delete", 0, 3))),
            keyboards = base.keyboards + Keyboard("style-board", "Style board", listOf("style-group"), stateIds = listOf("fill", "rim")),
        )
        val c = repo.config
        c.saveDraftJson(Codec.encode(ws))
        val fillEdit = c.setVariantStyleOverride("style-key", listOf(StateCondition("fill", "on")),
            StyleProperties(background = "#FF276641"))
        assertTrue(fillEdit.toString(), fillEdit is dev.mollikey.core.config.EditResult.Applied)
        val rimEdit = c.setVariantStyleOverride("style-key", listOf(StateCondition("rim", "on")),
            StyleProperties(borderWidthDp = 8f, borderColor = "#FFE9A62D"))
        assertTrue(rimEdit.toString(), rimEdit is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(c.activate() is ActivateResult.Activated)
        open("style-board", probe = "x")

        val density = ctx.resources.displayMetrics.density
        fun awaitColors(background: Int, edge: Int) {
            val end = SystemClock.uptimeMillis() + 5000
            var pixels = 0 to 0
            while (SystemClock.uptimeMillis() < end) {
                var x = 0; var top = 0f
                inst.runOnMainSync {
                    val service = TestHooks.ime()!!
                    val bounds = TestHooks.keyBounds(service, "x")!!
                    val center = TestHooks.keyCenterOnScreen(service, "x")!!
                    x = center.first.toInt()
                    top = center.second - bounds.height() / 2
                }
                val bitmap = ui.takeScreenshot()
                if (bitmap != null) {
                    try {
                        // Both samples are above the glyph. The edge sample is inside the 8dp border.
                        pixels = (bitmap.getPixel(x, (top + 12 * density).toInt()) and 0xFFFFFF) to
                            (bitmap.getPixel(x, (top + 3 * density).toInt()) and 0xFFFFFF)
                    } finally {
                        bitmap.recycle()
                    }
                    if (pixels == (background to edge)) return
                }
                SystemClock.sleep(100)
            }
            assertEquals("background and border pixels from the same IME frame", background to edge, pixels)
        }

        awaitColors(plain, plain)
        tap("Fill")
        awaitColors(fill, fill)
        tap("Rim")
        awaitColors(fill, border)
        shot("matching-state-styles")
        tap("x")
        waitFor("the styled key commits to the host") { text() == "x" }
        tap("Fill")
        awaitColors(plain, border)
        tap("Rim")
        awaitColors(plain, plain)
    }

    /** D63: refusing optional suggestions must not hide the conversion needed to finish the typed word. */
    @Test fun aNoSuggestionsFieldStillShowsAndAcceptsPinyinCandidates() {
        open("chinese-pinyin")
        val noSuggestions = android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        onHost { it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or noSuggestions }
        focusAndWait { it.second }
        waitFor("host no-suggestions flag received by MolliKey") {
            val info = TestHooks.ime()!!.currentInputEditorInfo
            info != null && info.inputType and noSuggestions != 0
        }
        type("nihao")
        onHost {
            val preedit = it.second.text
            assertEquals("the host receives the pre-edit", "nihao", preedit.toString())
            assertEquals("the host marks the composition start", 0,
                android.view.inputmethod.BaseInputConnection.getComposingSpanStart(preedit))
            assertEquals("the host marks the composition end", 5,
                android.view.inputmethod.BaseInputConnection.getComposingSpanEnd(preedit))
        }
        waitFor("visible Pinyin candidate despite the host flag", 5000) {
            val service = TestHooks.ime()!!
            TestHooks.stripShown(service) && "你好" in TestHooks.strip(service)
        }
        tapStrip("你好")
        waitFor("the host accepts the tapped conversion", 5000) {
            var accepted = ""; scenario.onActivity { accepted = it.second.text.toString() }
            accepted == "你好" && TestHooks.currentSession(TestHooks.ime()!!)!!.engine.composing.isEmpty()
        }
        onHost {
            assertEquals("acceptance finishes the host composition", -1,
                android.view.inputmethod.BaseInputConnection.getComposingSpanStart(it.second.text))
        }
    }

    private fun bar() = TestHooks.bar(TestHooks.ime()!!)

    /** A screenshot for people to look at (files/tour), next to the editor's screen tour. */
    private fun shot(name: String) {
        SystemClock.sleep(600)
        val b = ui.takeScreenshot() ?: return
        val dir = java.io.File(ctx.filesDir, "tour").apply { mkdirs() }
        java.io.File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * D72 (owner, 24 October): the bar follows the moment. An empty field: More, Paste, Voice. After typing: only More.
     * A selection: Copy and Cut. After a cut: Undo. Suggestions take the bar while they apply. More runs any tool.
     */
    @UsesDeviceClipboard
    @Test fun theBarFollowsTheMoment() {
        open("english")
        waitFor("an empty field's bar", 5000) { bar().containsAll(listOf("More", "Paste", "Voice typing")) }
        assertTrue("not every tool at once: ${bar()}", "Undo" !in bar() && "Select all" !in bar() && "Copy" !in bar())
        type("hi"); tap("space")
        waitFor("typed", 5000) { text() == "hi " }
        // Copies or suggestions left by earlier tests may share the bar; what matters is that the empty-field tools are gone.
        waitFor("no empty-field tools while typing", 5000) { "More" in bar() && bar().none { it in listOf("Paste", "Voice typing", "Copy", "Cut", "Undo") } }
        onHost { it.editor.setSelection(0, 2) }
        waitFor("a selection's tools", 5000) { bar().containsAll(listOf("Copy", "Cut")) }
        tapStrip("Cut")
        waitFor("cut", 5000) { text() == " " }
        waitFor("Undo after a change", 5000) { "Undo" in bar() }
        // A phrase matches: suggestions take the bar; once it's used, More comes back.
        onHost { it.editor.setText(""); it.editor.setSelection(0) }
        type("pl")
        waitFor("a suggestion instead of the tools", 5000) { "please help me" in bar() && "More" !in bar() }
        tapStrip("please help me")
        waitFor("More again", 5000) { "More" in bar() }
        // More holds every tool and runs it: Select all is not in the bar but one tap away.
        tapStrip("More")
        val ime = TestHooks.ime()!!
        waitFor("the panel", 5000) { TestHooks.toolsPanel(ime)?.any { it.first == "Select all" } == true }
        inst.runOnMainSync { TestHooks.toggleTool(ime, "Select all") }
        waitFor("everything selected, panel closed", 5000) {
            var sel = 0 to 0; scenario.onActivity { sel = it.editor.selectionStart to it.editor.selectionEnd }
            sel.first == 0 && sel.second == text().length && TestHooks.toolsPanel(ime) == null
        }
    }

    /** D50: the voice key hands over to the phone's voice keyboard, or says plainly why it can't. MolliKey never listens. */
    @Test fun theVoiceKeyHandsOverOrSaysWhyNot() {
        open("english")
        waitFor("the voice key", 5000) { "Voice typing" in bar() }
        var available = false
        inst.runOnMainSync { available = TestHooks.currentSession(TestHooks.ime()!!)!!.isAvailable(dev.mollikey.core.model.Effect.VoiceInput("v")) }
        if (!available) {
            tapStrip("Voice typing")
            waitFor("the reason", 5000) { TestHooks.ime()?.let(TestHooks::lastNotice)?.contains("Voice typing") == true }
        } else {
            // Never a silent nothing (D54): voice typing takes over, or Android's keyboard settings open to turn it on,
            // or the other keyboard (with its own microphone) takes over; the bar says which.
            val before = shell("settings get secure default_input_method").trim()
            var handedTo: String? = null
            try {
                tapStrip("Voice typing")
                waitFor("a hand-over or a way to turn voice typing on", 8000) {
                    val current = shell("settings get secure default_input_method").trim()
                    if (current != before) { handedTo = current; true }
                    else TestHooks.ime()?.let(TestHooks::lastNotice)?.startsWith("Turn on") == true
                }
                handedTo?.let { target ->
                    val manager = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                    val method = manager.enabledInputMethodList.singleOrNull { it.id == target }
                    assertNotNull("handover selects an enabled IME", method)
                    val modes = manager.getEnabledInputMethodSubtypeList(method!!, true).map { it.mode }.distinct().sorted()
                    // Component metadata only, never field content; distinguishes the two legacy token paths.
                    android.util.Log.i("MolliKeyTest", "Voice handover API ${android.os.Build.VERSION.SDK_INT}: $target; enabled modes=$modes")
                }
            } finally {
                if (TestHooks.ime()?.let(TestHooks::lastNotice)?.startsWith("Turn on") == true) shell("input keyevent KEYCODE_BACK")
                shell("ime set $ime")
            }
        }
    }

    /**
     * D54: the bar's first tool opens the tools panel in place of the keys. Adding a tool to a built-in keyboard's bar
     * makes your own keyboard (the built-in is never changed), and the tool is in the bar at once.
     */
    @Test fun theToolsPanelAddsAToolInOneTap() {
        open("english")
        waitFor("the bar", 5000) { "More" in bar() }
        shot("ime-bar")
        tapStrip("More")
        inst.runOnMainSync { TestHooks.toolsPanelEditing(TestHooks.ime()!!) }   // D72: the pencil: choose the bar's tools
        val ime = TestHooks.ime()!!
        waitFor("the panel, with what is in the bar", 5000) { TestHooks.toolsPanel(ime)?.let { t -> ("Paste" to true) in t && ("Select all" to false) in t } == true }
        val shipped = listOf("tools", "undo", "redo", "copy", "cut", "paste", "voice")
        try {
            inst.runOnMainSync { TestHooks.toggleTool(ime, "Select all") }
            waitFor("select all added", 15000) { !TestHooks.toolsBusy(ime) && TestHooks.toolsPanel(ime)?.contains("Select all" to true) == true }
            shot("ime-panel")
            // D57: the built-in keyboard's bar is changed in place; no keyboard of one's own is made.
            assertEquals("still the built-in keyboard", "english", repo.selectedKeyboardId ?: "english")
            assertEquals(shipped + "select-all", repo.config.barTools("english").map { it.second?.key })
            inst.runOnMainSync { TestHooks.toggleTool(ime, "Select all") }
            waitFor("select all removed again", 15000) { !TestHooks.toolsBusy(ime) && TestHooks.toolsPanel(ime)?.contains("Select all" to false) == true }
            assertEquals(shipped, repo.config.barTools("english").map { it.second?.key })
            inst.runOnMainSync { TestHooks.closeToolsPanel(ime) }
            waitFor("the keys again", 5000) { TestHooks.toolsPanel(ime) == null }
        } finally {
            // The bar as the app ships it, for the tests after this one.
            if (repo.config.barTools("english").map { it.second?.key } != shipped) { repo.config.restoreBuiltIns(); repo.config.activate() }
        }
    }

    @Test fun aRefinedToolbarAddsAWholeToolAndKeepsTypingAfterRemovalAndHistory() {
        val config = repo.config
        val initial = config.draft().workspace!!
        val gid = initial.keyboards.single { it.id == "english" }.toolbarGroupId!!
        val originalGroup = initial.groups.single { it.id == gid }
        val layout = initial.layouts.single { it.id == originalGroup.layoutId }
        assertTrue(config.resizeLayout(layout.id, layout.rows, layout.columns + 1) is dev.mollikey.core.config.EditResult.Applied)
        val first = originalGroup.placements.first()
        assertTrue(config.resizePlacementHalfColumns(gid, first.row, first.column, first.rowSpan, 3) is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(config.activate() is ActivateResult.Activated)
        open("english")
        val before = config.draftJson()
        val beforeGroup = config.draft().workspace!!.groups.single { it.id == gid }
        val beforeEnd = beforeGroup.placements.maxOf { it.column + it.columnSpan }
        tapStrip("More")
        inst.runOnMainSync { TestHooks.toolsPanelEditing(TestHooks.ime()!!) }
        val imeService = TestHooks.ime()!!
        waitFor("Select all can be added", 5000) { TestHooks.toolsPanel(imeService)?.contains("Select all" to false) == true }
        try {
            inst.runOnMainSync { TestHooks.toggleTool(imeService, "Select all") }
            waitFor("a whole tool added on the refined grid", 15000) {
                !TestHooks.toolsBusy(imeService) && TestHooks.toolsPanel(imeService)?.contains("Select all" to true) == true
            }
            val added = config.draftJson()
            val w = config.draft().workspace!!; val group = w.groups.single { it.id == gid }
            val grid = w.layouts.single { it.id == group.layoutId }
            val placement = group.placements.single { it.buttonId !in beforeGroup.placements.map { p -> p.buttonId } }
            assertEquals(2, placement.columnSpan)
            assertEquals(beforeEnd + 2, grid.columns)
            inst.runOnMainSync { TestHooks.toggleTool(imeService, "Select all") }
            waitFor("tool removed", 15000) { !TestHooks.toolsBusy(imeService) && TestHooks.toolsPanel(imeService)?.contains("Select all" to false) == true }
            inst.runOnMainSync { TestHooks.closeToolsPanel(imeService) }
            waitFor("keys visible again", 5000) { TestHooks.toolsPanel(imeService) == null }
            assertTrue(config.undo() is dev.mollikey.core.config.EditResult.Applied)
            assertEquals(added, config.draftJson())
            assertTrue(config.undo() is dev.mollikey.core.config.EditResult.Applied)
            assertEquals(before, config.draftJson())
            assertTrue(config.activate() is ActivateResult.Activated)
            settle(); tap("a"); tap("space"); tap("b"); tap("⌫"); assertEquals("a ", text())
        } finally { inst.runOnMainSync { TestHooks.ime()?.let(TestHooks::closeToolsPanel) } }
    }

    /** D50: what was copied is offered in the bar and a tap pastes it; private copies and password fields never show it. */
    @UsesDeviceClipboard
    @Test fun whatYouCopiedIsOfferedAndATapPastesIt() {
        repo.clipboardChips = true
        open("english")
        setClip("meet at the station")
        waitFor("the copy offered", 5000) { bar().any { it.contains("meet at the station") } }
        tapStrip(bar().first { it.contains("meet at the station") })
        waitFor("pasted", 5000) { text() == "meet at the station" }
        // Marked private by the app that copied it (a password manager): never shown.
        inst.runOnMainSync {
            val c = android.content.ClipData.newPlainText("secret", "hunter2")
            c.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            clipboard.setPrimaryClip(c)
        }
        SystemClock.sleep(800)
        assertTrue("a private copy never shows: ${bar()}", bar().none { it.contains("hunter2") })
        // And nothing copied shows in a password field.
        focusAndWait { it.password }
        SystemClock.sleep(800)
        assertTrue("no copies in a password field: ${bar()}", bar().none { it.contains("meet at") })
        // Turned off: not shown.
        focusAndWait { it.editor }
        repo.clipboardChips = false
        focusAndWait { it.second }
        SystemClock.sleep(800)
        assertTrue("turned off: ${bar()}", bar().none { it.contains("meet at") })
        repo.clipboardChips = true
    }

    /** D51: what the keyboard switched on while on screen is all switched off once it is hidden, and comes back when shown. */
    @UsesDeviceClipboard
    @Test fun hidingTheKeyboardSwitchesEverythingOff() {
        repo.clipboardChips = true
        open("communication", probe = "Yes")
        tap("Yes")   // a spoken tile: speech is switched on
        val ime = TestHooks.ime()!!
        waitFor("the watcher and speech on", 8000) { TestHooks.resourcesOn(ime).containsAll(listOf("clipboard watcher", "speech or key sounds")) }
        assertTrue(TestHooks.switchedOn(ime).toString(), TestHooks.switchedOn(ime).containsAll(
            listOf("clipboard watcher", "suggestion requests", "spell checker connection", "speech and key sounds")))
        val imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        onHost { imm.hideSoftInputFromWindow(it.editor.windowToken, 0) }
        waitFor("everything off once hidden", 8000) { TestHooks.resourcesOn(ime).isEmpty() && TestHooks.switchedOn(ime).isEmpty() }
        onHost { it.focus(it.editor); imm.showSoftInput(it.editor, 0) }
        waitFor("the watcher back when shown again", 8000) { "clipboard watcher" in TestHooks.resourcesOn(ime) }
    }

    /**
     * D56: a plugin app, once chosen, answers through PluginProtocol; MolliKey shows and applies its answer, and lets
     * go of the app when the keyboard hides. Never chosen by default.
     */
    @Test fun aChosenPluginSuggestsAndIsLetGoWhenHidden() {
        val plugin = "plugin:${ctx.packageName}/.TestPluginService"
        val before = repo.bridgeSettings
        try {
            val providers = dev.mollikey.app.bridge.PluginProvider.discover(ctx)
            assertTrue("the test plugin is found", providers.any { it.info.id == plugin })
            assertTrue("not chosen by default", dev.mollikey.core.bridge.BridgeSettings.defaults(providers).choices.values.none { it.providerId == plugin })
            repo.bridgeSettings = dev.mollikey.core.bridge.BridgeSettings()
                .with(dev.mollikey.core.bridge.Capability.COMPLETION, dev.mollikey.core.bridge.BridgeSettings.Choice(true, plugin))
            open("english")
            type("hel")
            waitFor("the plugin's word", 8000) { "hello" in bar() }
            tapStrip("hello")
            waitFor("applied by MolliKey (a finished word gets its space)", 5000) { text() == "hello " }
            val ime = TestHooks.ime()!!
            assertTrue(TestHooks.pluginOpen(ime))
            val imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            onHost { imm.hideSoftInputFromWindow(it.editor.windowToken, 0) }
            waitFor("let go once hidden", 8000) { !TestHooks.pluginOpen(ime) }
        } finally { repo.bridgeSettings = before }
    }

    @Test fun hangulComposes() {
        open("korean")
        type("ㅎㅏㄴㄱㅡㄹ")
        waitFor("한글 in editor", 3000) { text() == "한글" }
    }

    @Test fun frenchLongPressAccentPopup() {
        open("french")
        val (x, y) = center("e"); val t = SystemClock.uptimeMillis(); val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, x, y, t)
        SystemClock.sleep(800); inst.waitForIdleSync()          // the hold is the gesture
        val (px, py) = center("é")
        inject(MotionEvent.ACTION_MOVE, px, py, t); inject(MotionEvent.ACTION_UP, px, py, t)
        awaitTouchHandled(n)
        assertEquals("é", text())
    }

    /** Regression: releasing a long-press in place must not select a popup key (popup must not cover its anchor). */
    @Test fun longPressReleaseInPlaceKeepsPopupOpenAndTypesNothing() {
        open("french")
        val (x, y) = center("e"); val t = SystemClock.uptimeMillis(); val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, x, y, t); SystemClock.sleep(800); inject(MotionEvent.ACTION_UP, x, y, t)   // the hold is the gesture
        awaitTouchHandled(n)
        assertEquals("", text())
        var popup: String? = null; inst.runOnMainSync { popup = TestHooks.ime()?.let(TestHooks::currentSession)?.state?.popupGroupId }
        assertEquals("fr-e-popup", popup)
        tap("è")
        assertEquals("è", text())
    }

    @Test fun draggingAPopupKeyStepsBeforeReleaseAndDismissesItAfterward() {
        val base = Templates.workspace()
        val mainLayout = Layout("stepped-popup-main-layout", rows = 2, columns = 2)
        val popupLayout = Layout("stepped-popup-options-layout", rows = 1, columns = 1)
        val anchor = Button("stepped-popup-anchor", presentation = Presentation("Open step options"),
            bindings = listOf(Binding(Trigger.LONG_PRESS, "stepped-popup-show")))
        val regular = Button("stepped-popup-regular", presentation = Presentation("Regular key"),
            bindings = listOf(Binding(Trigger.TAP, "stepped-popup-regular-output")))
        val option = Button("stepped-popup-option", presentation = Presentation("Stepped option"),
            bindings = listOf(Binding(Trigger.TAP, "stepped-popup-tap-output"),
                Binding(Trigger.DRAG_STEP_RIGHT, "stepped-popup-step-output", 12f)))
        val grid = Group("stepped-popup-main", layoutId = mainLayout.id,
            placements = listOf(Placement(anchor.id, 1, 0), Placement(regular.id, 1, 1)))
        val popup = Group("stepped-popup-options", layoutId = popupLayout.id,
            placements = listOf(Placement(option.id, 0, 0)))
        val board = Keyboard("stepped-popup-board", groupIds = listOf(grid.id))
        val fixture = base.copy(keyboards = base.keyboards + board,
            layouts = base.layouts + listOf(mainLayout, popupLayout), groups = base.groups + listOf(grid, popup),
            buttons = base.buttons + listOf(anchor, regular, option), effects = base.effects + listOf(
                Effect.ShowPopup("stepped-popup-show", popup.id), Effect.CommitText("stepped-popup-regular-output", "g"),
                Effect.CommitText("stepped-popup-tap-output", "t"), Effect.CommitText("stepped-popup-step-output", "s")))
        assertTrue(repo.config.saveDraftJson(Codec.encode(fixture)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        open(board.id, "Open step options")

        val (anchorX, anchorY) = center("Open step options")
        val held = SystemClock.uptimeMillis()
        val beforeHold = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, anchorX, anchorY, held)
        try { center("Stepped option") } finally { inject(MotionEvent.ACTION_UP, anchorX, anchorY, held) }
        awaitTouchHandled(beforeHold)
        assertEquals("", text())

        val (x, y) = center("Stepped option")
        val density = TestHooks.keyboardView(TestHooks.ime()!!)!!.resources.displayMetrics.density
        val endX = x + 30f * density
        val down = SystemClock.uptimeMillis()
        val beforeDrag = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, x, y, down)
        try {
            inject(MotionEvent.ACTION_MOVE, endX, y, down)
            waitFor("both popup steps before release") { text() == "ss" }
            assertEquals(popup.id, TestHooks.currentSession(TestHooks.ime()!!)!!.state.popupGroupId)
        } finally { inject(MotionEvent.ACTION_UP, endX, y, down) }
        awaitTouchHandled(beforeDrag)
        waitFor("release dismisses the popup") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "Stepped option") } == null }
        tap("Regular key")
        assertEquals("ssg", text())
    }

    @Test fun releasingAHoldBeforeItsQueuedTimerRunsKeepsTheLongPressAction() {
        open("french")
        val (x, y) = center("e"); val n = touchesFinished()
        // Deliver DOWN and UP through the real view on one main-thread turn. Blocking only this test turn
        // ensures the posted timer cannot run first; a busy UI must not turn the held key into a tap.
        inst.runOnMainSync {
            val view = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val s = view.session!!
            val key = s.activeGroup.keys.single { s.face(it).presentation.text == "e" }
            val location = IntArray(2); view.getLocationOnScreen(location)
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x - location[0], y - location[1], 0)
            try { assertTrue(view.onTouchEvent(down)) } finally { down.recycle() }
            SystemClock.sleep(key.timing.longPressMs + 80)
            val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x - location[0], y - location[1], 0)
            try { assertTrue(view.onTouchEvent(up)) } finally { up.recycle() }
        }
        awaitTouchHandled(n)
        assertEquals("a delayed hold must not type the tap letter", "", text())
        var popup: String? = null
        inst.runOnMainSync { popup = TestHooks.currentSession(TestHooks.ime()!!)!!.state.popupGroupId }
        assertEquals("fr-e-popup", popup)
        tap("è"); assertEquals("è", text())
    }

    @Test fun communicationBoardTypesPhrase() {
        open("communication")
        tap("Water")
        waitFor("phrase typed", 3000) { text() == "I would like some water" }
    }

    /** REPEAT: holding ⌫ keeps deleting, and deleting stops on release. */
    @Test fun holdingDeleteRepeatsUntilRelease() {
        open("english")
        type("hello"); tap("space"); type("world")
        val (x, y) = center("⌫"); val t = SystemClock.uptimeMillis(); val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, x, y, t)
        SystemClock.sleep(900)                                   // the hold is the gesture: 400 ms delay, then every 60 ms
        inject(MotionEvent.ACTION_UP, x, y, t)
        awaitTouchHandled(n)
        val afterRelease = text()
        assertTrue("several characters deleted by one hold: '$afterRelease'", afterRelease.length <= "hello world".length - 3)
        assertTrue("deleted from the end: '$afterRelease'", "hello world".startsWith(afterRelease))
        SystemClock.sleep(500)                                   // a negative observation: nothing may happen in this time
        assertEquals("deleting stops on release", afterRelease, text())
    }

    /** The colour on screen at [label]'s top strip (or [above] its top edge, which is the surface), once it settles on [rgb]. */
    private fun expectColourAt(label: String, rgb: Int, above: Boolean = false) {
        var bounds: android.graphics.RectF? = null; var centre: Pair<Float, Float>? = null
        waitFor("key '$label'", 5000) { val s = TestHooks.ime()!!; bounds = TestHooks.keyBounds(s, label); centre = TestHooks.keyCenterOnScreen(s, label); bounds != null && centre != null }
        val b = bounds!!; val dx = centre!!.first - b.centerX(); val dy = centre!!.second - b.centerY()
        val x = (b.centerX() + dx).toInt(); val y = (if (above) b.top + dy - 2 else b.top + dy + 4).toInt()
        // Polled off the main thread, which renders the IME; it fails if the colour never appears.
        var px = 0; val until = SystemClock.uptimeMillis() + 5000
        do { px = ui.takeScreenshot().getPixel(x, y) } while (px and 0xFFFFFF != rgb && SystemClock.uptimeMillis() < until)
        assertEquals("${if (above) "surface above" else "key"} '$label': ${Integer.toHexString(px)}", rgb, px and 0xFFFFFF)
    }

    private fun activateAndAwaitReload() {
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        waitFor("session on the new generation") { TestHooks.ime()?.let(TestHooks::currentSession)?.bundle === repo.config.active().bundle }
        settle()
    }

    /**
     * Theme/Style slice (D37), the owner's chain in the real IME: a new profile → a new theme → the keyboard → a group
     * override → a button override → pixels; then a shared edit reaches every dependent, and a detached key stops
     * following shared edits.
     */
    @Test fun aSharedStyleRendersFollowsSharedEditsAndStopsAfterDetach() {
        fun ok(r: dev.mollikey.core.config.EditResult) = r as? dev.mollikey.core.config.EditResult.Applied ?: error("not applied: $r")
        val c = repo.config
        val ocean = 0x003366; val green = 0x006633; val wine = 0x660033; val red = 0x8B0000; val night = 0x000814
        fun argb(rgb: Int) = "#FF%06X".format(rgb)
        val style = ok(c.createStyleProfile("Ocean")).createdId!!
        ok(c.setStyleProfileLook(style, dev.mollikey.core.edit.StyleLook.NORMAL, StyleProperties(background = argb(ocean), foreground = "#FFFFFFFF")))
        val surface = ok(c.createStyleProfile("Night")).createdId!!
        ok(c.setStyleProfileLook(surface, dev.mollikey.core.edit.StyleLook.NORMAL, StyleProperties(background = argb(night))))
        val theme = ok(c.createTheme("Ocean")).createdId!!
        ok(c.setThemeStyle(theme, dev.mollikey.core.edit.ThemeSlot.BUTTON, style))
        ok(c.setThemeStyle(theme, dev.mollikey.core.edit.ThemeSlot.KEYBOARD, surface))
        ok(c.setThemeStyle(theme, dev.mollikey.core.edit.ThemeSlot.GROUP, surface))
        ok(c.setTheme("english", theme))
        ok(c.setGroupStyleOverride("latin", StyleProperties(foreground = "#FFFFEB3B")))
        ok(c.setButtonStyleOverride("key-w", StyleProperties(background = argb(red))))
        ok(c.setButtonStyleProfile("key-r", style))
        assertTrue(c.activate() is ActivateResult.Activated)
        open("english")

        expectColourAt("q", ocean); expectColourAt("r", ocean); expectColourAt("w", red)
        expectColourAt("q", night, above = true)
        var fg: String? = null
        inst.runOnMainSync { val s = TestHooks.currentSession(TestHooks.ime()!!)!!; fg = s.face(s.activeGroup.keys.first { it.buttonId == "key-q" }).style.foreground }
        assertEquals("the group override (text colour only) reaches the running IME", "#FFFFEB3B", fg)

        ok(c.setStyleProfileLook(style, dev.mollikey.core.edit.StyleLook.NORMAL, StyleProperties(background = argb(green), foreground = "#FFFFFFFF")))
        activateAndAwaitReload()
        expectColourAt("q", green); expectColourAt("r", green); expectColourAt("w", red)

        ok(c.detachStyle(dev.mollikey.core.edit.StyleUser.OfButton("key-r")))
        ok(c.setStyleProfileLook(style, dev.mollikey.core.edit.StyleLook.NORMAL, StyleProperties(background = argb(wine), foreground = "#FFFFFFFF")))
        activateAndAwaitReload()
        expectColourAt("q", wine)
        expectColourAt("r", green)   // detached: no longer follows the shared style
        tap("q"); assertEquals("q", text())
    }

    /**
     * Feedback slice (D38), the owner's chain in the real IME: a new profile on the keyboard → a group override → a key
     * override; each press's cue shows the keyboard default, the group override only in that group, the key override
     * only on that key; then a shared edit reaches the keyboard, a detached copy stops following, and resetting the
     * group override restores the inherited behaviour. Speech names keys, never what they type.
     */
    @Test fun feedbackProfilesAndOverridesFollowTheirOwnersInTheRunningIme() {
        fun ok(r: dev.mollikey.core.config.EditResult) = r as? dev.mollikey.core.config.EditResult.Applied ?: error("not applied: $r")
        val c = repo.config
        val p = ok(c.createFeedbackProfile("Firm")).createdId!!
        ok(c.setFeedbackProfileSettings(p, FeedbackProfile(haptic = true, hapticStrength = HapticStrength.STRONG, sound = false, speak = false)))
        ok(c.setFeedbackProfileFor(dev.mollikey.core.edit.FeedbackUser.OfKeyboard("english"), p))
        ok(c.setGroupFeedbackOverride("latin", FeedbackProfile(speak = true, spokenSource = SpokenFeedbackSource.LABEL)))
        ok(c.setButtonFeedbackOverride("key-q", FeedbackProfile(haptic = false)))
        assertTrue(c.activate() is ActivateResult.Activated)
        open("english")
        fun cue(label: String): dev.mollikey.core.resolve.FeedbackCue { tap(label); return TestHooks.lastFeedback(TestHooks.ime()!!)!! }

        val w = cue("w")
        assertEquals("keyboard profile", HapticStrength.STRONG, w.haptic)
        assertEquals("group override (speech) names the key", "w", w.spokenText)
        val q = cue("q")
        assertNull("the key override turns vibration off for q only", q.haptic)
        assertEquals("q", q.spokenText)
        tap("?123")
        waitFor("symbols") { TestHooks.ime()?.let(TestHooks::currentSession)?.state?.groupId == "symbols" }
        val one = cue("1")
        assertEquals(HapticStrength.STRONG, one.haptic)
        assertNull("the latin group's override doesn't reach the symbols group", one.spokenText)
        assertEquals("wq1", text())

        ok(c.setFeedbackProfileSettings(p, FeedbackProfile(haptic = true, hapticStrength = HapticStrength.MEDIUM)))
        activateAndAwaitReload()
        assertEquals("a shared edit reaches the keyboard", HapticStrength.MEDIUM, cue("w").haptic)

        ok(c.detachFeedback(dev.mollikey.core.edit.FeedbackUser.OfKeyboard("english")))
        ok(c.setFeedbackProfileSettings(p, FeedbackProfile(haptic = false)))
        activateAndAwaitReload()
        assertEquals("the detached keyboard no longer follows the original", HapticStrength.MEDIUM, cue("w").haptic)

        ok(c.setGroupFeedbackOverride("latin", null))
        activateAndAwaitReload()
        assertNull("reset to inherited: no speech again", cue("w").spokenText)
        assertEquals("wq1www", text())
    }

    /**
     * Regression for the intermittent API 36 failure (an accent typed on a release in place): the keyboard view shifts
     * inside its window while a still finger holds the long-press (as an insets change can do), so the same screen
     * point now lies over the pop-up key that overlaps the anchor. Releasing without moving must still select nothing.
     * Deterministic: the shift is made on purpose, with the overlapping pop-up from the test above.
     */
    @Test fun aStillFingerSelectsNothingEvenIfTheKeyboardShiftsUnderIt() {
        val ws = Templates.workspace()
        val popupKeys = (1..5).map { i -> Button("tall-$i", presentation = Presentation("#$i"), bindings = listOf(Binding(Trigger.TAP, "tall-commit-$i"))) }
        val anchor = Button("tall-anchor", presentation = Presentation("⚓"),
            bindings = listOf(Binding(Trigger.TAP, "tall-commit-a"), Binding(Trigger.LONG_PRESS, "tall-show")))
        val tallWs = ws.copy(
            keyboards = ws.keyboards + Keyboard("tall-popup-test", "Tall popup test", listOf("tall-main")),
            layouts = ws.layouts + Layout("tall-main", rows = 4, columns = 2) + Layout("tall-popup", rows = 5, columns = 1, padding = 6f),
            groups = ws.groups + Group("tall-main", layoutId = "tall-main", placements = listOf(Placement("tall-anchor", 0, 0), Placement("delete", 0, 1))) +
                Group("tall-popup", layoutId = "tall-popup", placements = popupKeys.mapIndexed { i, b -> Placement(b.id, i, 0) }),
            buttons = ws.buttons + anchor + popupKeys,
            effects = ws.effects + Effect.CommitText("tall-commit-a", "a") + Effect.ShowPopup("tall-show", "tall-popup") +
                (1..5).map { Effect.CommitText("tall-commit-$it", "$it") },
        )
        repo.config.saveDraftJson(Codec.encode(tallWs)); assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("tall-popup-test")
        val (x, y) = center("⚓"); val t = SystemClock.uptimeMillis(); val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, x, y, t)
        // Whatever fails below, the pointer is released: a test that aborts mid-gesture must not leave a stuck
        // touch stream that makes every later injected DOWN fail.
        var released = false
        try {
            SystemClock.sleep(800)                              // the hold is the gesture
            var popupKeyUnderFinger: String? = null
            inst.runOnMainSync {
                // Move the keyboard up under the still finger by the anchor's height, the way an insets change does it:
                // the input root's bottom padding (navigation bar) grows. The window is bottom-aligned, so its keys rise.
                val root = TestHooks.keyboardView(TestHooks.ime()!!)!!.parent as android.view.View
                val h = TestHooks.keyBounds(TestHooks.ime()!!, "⚓")!!.height().toInt()
                root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom + h)
            }
            // The window re-lays out asynchronously: wait until the anchor has actually moved on screen.
            waitFor("the keyboard to move under the finger", 5000) { TestHooks.keyCenterOnScreen(TestHooks.ime()!!, "⚓")!!.second < y - 1 }
            inst.runOnMainSync {
                val svc = TestHooks.ime()!!
                // keyBounds() covers main keys only; pop-up keys are the anchor's size, so test against their centres.
                val a = TestHooks.keyBounds(svc, "⚓")!!
                popupKeyUnderFinger = (1..5).map { "#$it" }.firstOrNull { l ->
                    TestHooks.keyCenterOnScreen(svc, l)?.let { (cx, cy) -> kotlin.math.abs(cx - x) < a.width() / 2 && kotlin.math.abs(cy - y) < a.height() / 2 } == true }
            }
            var diag = ""
            inst.runOnMainSync { val svc = TestHooks.ime()!!
                diag = "finger=$x,$y popup=${TestHooks.currentSession(svc)?.state?.popupGroupId} anchor=${TestHooks.keyCenterOnScreen(svc, "⚓")} " +
                    (1..5).joinToString { l -> "#$l=${TestHooks.keyCenterOnScreen(svc, "#$l")}/${TestHooks.keyBounds(svc, "#$l")}" } }
            assertNotNull("precondition: after the shift a pop-up key lies under the still finger [$diag]", popupKeyUnderFinger)
            inject(MotionEvent.ACTION_UP, x, y, t); released = true
        } finally { if (!released) runCatching { inject(MotionEvent.ACTION_CANCEL, x, y, t) } }
        awaitTouchHandled(n)
        assertEquals("a still finger selects nothing", "", text())
        var popup: String? = null; inst.runOnMainSync { popup = TestHooks.ime()?.let(TestHooks::currentSession)?.state?.popupGroupId }
        assertEquals("the pop-up stays open for a tap", "tall-popup", popup)
    }

    /**
     * Language slice (D39), the owner's chain in the real IME: a new language profile (Han writing, Pinyin) on a new
     * keyboard that reuses the English keyboard's Latin group. The same physical keys compose Pinyin there, offer
     * candidates and commit the one tapped in the candidate bar; on English they type directly. The key geometry is
     * identical: only the interpretation differs.
     */
    @Test fun theSameKeysAreInterpretedByEachKeyboardsLanguage() {
        fun ok(r: dev.mollikey.core.config.EditResult) = r as? dev.mollikey.core.config.EditResult.Applied ?: error("not applied: $r")
        val c = repo.config
        val p = ok(c.createLanguageProfile("Chinese test", "zh-Hans")).createdId!!
        ok(c.setWritingSystems(p, listOf("han")))
        ok(c.setInputMethod(p, InputMethodKind.PINYIN))
        val kb = ok(c.createKeyboard("Pinyin test", "latin", declareNeededStates = true)).createdId!!
        ok(c.setLanguageProfile(kb, p))
        assertTrue(c.activate() is ActivateResult.Activated)
        fun keyRects(): List<android.graphics.RectF?> { var r = emptyList<android.graphics.RectF?>(); inst.runOnMainSync { val svc = TestHooks.ime()!!; r = listOf("q", "a", "z", "n", "h").map { TestHooks.keyBounds(svc, it) } }; return r }

        open(kb)
        val composedGeometry = keyRects()
        type("nihao")
        var composing = ""; var candidates = emptyList<String>()
        inst.runOnMainSync { val e = TestHooks.currentSession(TestHooks.ime()!!)!!.engine; composing = e.composing; candidates = e.candidates }
        assertEquals("composition", "nihao", composing)
        assertTrue("candidates: $candidates", "你好" in candidates)
        var at: Pair<Float, Float>? = null
        waitFor("the candidate in the bar", 5000) { at = TestHooks.candidateCenterOnScreen(TestHooks.ime()!!, "你好"); at != null }
        val t = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, at!!.first, at!!.second, t); SystemClock.sleep(40); inject(MotionEvent.ACTION_UP, at!!.first, at!!.second, t)
        awaitEditsApplied()
        waitFor("the candidate committed", 5000) { text() == "你好" }

        scenario.close(); open("english")
        assertEquals("the same group has the same geometry on both keyboards", composedGeometry, keyRects())
        type("nihao")
        assertEquals("the same keys type directly in English", "nihao", text())
    }

    /**
     * Asset slice (D40), the owner's whole lifecycle in the real IME. A user picture and a user sound come in through
     * the picker's path (read through the content resolver, checked, copied into MolliKey), and the source files are
     * then deleted. The picture shows on a key and the sound plays as its feedback. The keyboard is exported as an
     * archive, the configuration and owned files are wiped, and the archive is imported: the same picture renders and
     * the same sound plays, from the imported copies.
     */
    @Test fun aUserPictureAndSoundSurviveExportWipeAndImport() {
        fun ok(r: dev.mollikey.core.config.EditResult) = r as? dev.mollikey.core.config.EditResult.Applied ?: error("not applied: $r")
        val c = repo.config
        val red = 0xE01010
        val picture = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF000000.toInt() or red) }
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val sound = run {
            val n = 4000; val data = ByteArray(n * 2) { i -> val v = ((i / 2) % 20 - 10) * 2500; if (i % 2 == 0) v.toByte() else (v shr 8).toByte() }
            fun le(v: Int, k: Int) = ByteArray(k) { (v shr (8 * it)).toByte() }
            "RIFF".toByteArray() + le(36 + data.size, 4) + "WAVEfmt ".toByteArray() + le(16, 4) + le(1, 2) + le(1, 2) +
                le(16000, 4) + le(32000, 4) + le(2, 2) + le(16, 2) + "data".toByteArray() + le(data.size, 4) + data
        }
        // Through the picker's path: a URI read by the content resolver; then the source is gone.
        fun picked(name: String, bytes: ByteArray): ByteArray {
            val f = java.io.File(ctx.cacheDir, name).apply { writeBytes(bytes) }
            return ctx.contentResolver.openInputStream(android.net.Uri.fromFile(f))!!.use { it.readBytes() }.also { f.delete() }
        }
        val img = ok(c.addAsset("Red picture", picked("red.png", picture))).createdId!!
        val snd = ok(c.addAsset("Buzz", picked("buzz.wav", sound))).createdId!!
        ok(c.setButtonPresentation("key-q", "q", "", img, ""))
        ok(c.setButtonFeedbackOverride("key-q", FeedbackProfile(sound = true, soundAssetId = snd)))
        assertTrue(c.activate() is ActivateResult.Activated)

        fun pictureShows() {
            var b: android.graphics.RectF? = null; var centre: Pair<Float, Float>? = null
            waitFor("key q", 5000) { val s = TestHooks.ime()!!; b = TestHooks.keyBounds(s, "q"); centre = TestHooks.keyCenterOnScreen(s, "q"); b != null && centre != null }
            val dx = centre!!.first - b!!.centerX(); val dy = centre!!.second - b!!.centerY()
            val x = (b!!.centerX() + dx).toInt(); val y = (b!!.top + b!!.height() * 0.35f + dy).toInt()
            var px = 0; val until = SystemClock.uptimeMillis() + 5000
            do { px = ui.takeScreenshot().getPixel(x, y) } while (px and 0xFFFFFF != red && SystemClock.uptimeMillis() < until)
            assertEquals("the picture on key q: ${Integer.toHexString(px)}", red, px and 0xFFFFFF)
        }
        fun soundPlays() {
            if (silenced()) {
                // A silenced phone plays no key sounds at all (by design): check that none played, and that the sound
                // itself is in the keyboard (it survived), which is what this test is about.
                repeat(3) { tap("q") }
                assertNull("silenced: no key sound", TestHooks.lastFeedbackSound(TestHooks.ime()!!))
                assertTrue("the sound is in the keyboard", repo.config.active().bundle.assets.values.any { it.sha256 == dev.mollikey.core.assets.AssetIngest.sha256(sound) })
                return
            }
            // Key sounds load once, asynchronously; the first presses may still use the system click.
            val until = SystemClock.uptimeMillis() + 8000
            while (TestHooks.lastFeedbackSound(TestHooks.ime()!!) == null && SystemClock.uptimeMillis() < until) tap("q")
            assertTrue("the key's sound played: ${TestHooks.lastFeedbackSound(TestHooks.ime()!!)}",
                TestHooks.lastFeedbackSound(TestHooks.ime()!!)?.let { id -> repo.config.active().bundle.assets[id]?.sha256 == dev.mollikey.core.assets.AssetIngest.sha256(sound) } == true)
        }
        open("english")
        pictureShows(); soundPlays()

        val archive = (c.exportKeyboardArchive("english") as dev.mollikey.core.config.ArchiveExport.Exported).bytes
        scenario.close()

        // A fresh start: built-in configuration active, and no owned files left.
        c.resetDraft(); assertTrue(c.activate() is ActivateResult.Activated)
        java.io.File(ctx.filesDir, "mollikey/assets/user").deleteRecursively()
        assertTrue(repo.config.active().bundle.assets.values.none { it.isUserFile })

        val imported = c.importKeyboardArchive(archive) as dev.mollikey.core.config.ImportResult.Imported
        assertTrue("never activated by importing", repo.config.active().bundle.assets.values.none { it.isUserFile })
        assertTrue(c.activate() is ActivateResult.Activated)
        open(imported.keyboardId)
        pictureShows(); soundPlays()
    }

    /**
     * D44, the outcome in real fields: a key that sends a recording puts it into a field that accepts recordings, and
     * types the author's fallback words into one that doesn't. Built with service commands; the UI path is certified elsewhere.
     */
    @Test fun aRecordingIsSentWhereAcceptedAndItsWordsTypedWhereNot() {
        fun ok(r: dev.mollikey.core.config.EditResult) = r as? dev.mollikey.core.config.EditResult.Applied ?: error("not applied: $r")
        val c = repo.config
        val wav = run {
            val data = ByteArray(8000) { (it % 7).toByte() }
            fun le(v: Int, k: Int) = ByteArray(k) { (v shr (8 * it)).toByte() }
            "RIFF".toByteArray() + le(36 + data.size, 4) + "WAVEfmt ".toByteArray() + le(16, 4) + le(1, 2) + le(1, 2) +
                le(16000, 4) + le(32000, 4) + le(2, 2) + le(16, 2) + "data".toByteArray() + le(data.size, 4) + data
        }
        val voice = ok(c.addAsset("Hello voice", wav)).createdId!!
        var board = ""
        ok(c.edit { ws -> dev.mollikey.core.edit.CreationFlows.newKeyboard(ws, "Voice board", dev.mollikey.core.edit.CreationFlows.GroupChoice.New("Main", 1, 3,
            dev.mollikey.core.edit.CreationFlows.KeyChoice.New("send", dev.mollikey.core.edit.KeyAction.SendRecording(voice, "hello")))).let { (w, id) -> board = id; w } })
        assertTrue(c.activate() is ActivateResult.Activated)
        open(board, probe = "send")

        tap("send")
        waitFor("the fallback words typed in a plain field", 5000) { text() == "hello" }

        scenario.onActivity { it.focus(it.media) }
        waitFor("the IME to serve the media field") { var f = false; scenario.onActivity { f = it.media.hasFocus() }; f && TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "send") } != null }
        settle()
        tap("send")
        waitFor("the recording delivered", 5000) { var n = 0; scenario.onActivity { n = it.mediaReceived.size }; n == 1 }
        var got = emptyList<String>(); var typed = ""
        scenario.onActivity { got = it.mediaReceived.toList(); typed = it.media.text.toString() }
        assertEquals(listOf("audio/wav"), got)
        assertEquals("nothing typed where the recording went through", "", typed)
    }

    /** Live reload: an activation while the keyboard is on screen replaces its session without reopening the field. */
    @Test fun activationWhileVisibleReloadsTheKeyboard() {
        open("english")
        type("a")
        val ws = Templates.workspace()
        val changed = ws.copy(effects = ws.effects.map { if (it is Effect.SendInputToken && it.token == "a") it.copy(token = "å") else it })
        repo.config.saveDraftJson(Codec.encode(changed))
        val generation = (repo.config.activate() as ActivateResult.Activated).generation
        waitFor("session on the new generation") { TestHooks.ime()?.let(TestHooks::currentSession)?.bundle === repo.config.active().bundle }
        type("a")
        assertEquals("aå", text())
        assertEquals(generation, repo.config.active().generation)
    }

    /** Authoring → validate → compile → activate → the running IME uses the new generation. */
    @Test fun activatedConfigurationChangesTheRunningKeyboard() {
        val ws = Templates.workspace()
        val changed = ws.copy(effects = ws.effects.map { if (it is Effect.SendInputToken && it.token == "a") it.copy(token = "å") else it })
        repo.config.saveDraftJson(Codec.encode(changed)); val r = repo.config.activate(); assertTrue(r is ActivateResult.Activated)
        open("english")
        type("a")
        assertEquals("å", text())
    }

    /** FEATURES §48: MoveCursor uses the field's own directional semantics (line up/down, whole-text start/end). */
    @Test fun cursorKeysMoveWithRealDirectionalSemantics() {
        val ws = Templates.workspace()
        val arrows = listOf(CursorDirection.LEFT to "←", CursorDirection.RIGHT to "→", CursorDirection.UP to "↑",
            CursorDirection.DOWN to "↓", CursorDirection.START to "⇤", CursorDirection.END to "⇥")
        val buttons = arrows.map { (d, label) ->
            Button("mv-${d.name.lowercase()}", presentation = Presentation(label), bindings = listOf(Binding(Trigger.TAP, "move-${d.name.lowercase()}")))
        }
        val cursorWs = ws.copy(
            keyboards = ws.keyboards + Keyboard("cursor-test", "Cursor test", listOf("cursor-test")),
            layouts = ws.layouts + Layout("cursor-test", rows = 1, columns = arrows.size + 1),
            groups = ws.groups + Group("cursor-test", layoutId = "cursor-test",
                placements = buttons.mapIndexed { i, b -> Placement(b.id, 0, i) } + Placement("delete", 0, arrows.size)),
            buttons = ws.buttons + buttons,
            effects = ws.effects + arrows.map { (d, _) -> Effect.MoveCursor("move-${d.name.lowercase()}", d) },
        )
        repo.config.saveDraftJson(Codec.encode(cursorWs)); assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("cursor-test")
        scenario.onActivity { it.editor.setText("abc\ndef"); it.editor.setSelection(7) }
        inst.waitForIdleSync()
        fun cursor(): Int { var c = -1; scenario.onActivity { c = it.editor.selectionStart }; return c }
        tap("↑"); assertEquals("up moves one line, to the same column", 3, cursor())
        tap("←"); assertEquals(2, cursor())
        tap("⇤"); assertEquals("start of the whole text", 0, cursor())
        tap("↓"); assertEquals("down moves one line", 4, cursor())
        tap("→"); assertEquals(5, cursor())
        tap("⇥"); assertEquals("end of the whole text", 7, cursor())
        assertEquals("abc\ndef", text())
    }

    /** The phone's ringer is on silent or vibrate: MolliKey plays no key sounds then (the tests check that instead). */
    private fun silenced() = (ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager).ringerMode !=
        android.media.AudioManager.RINGER_MODE_NORMAL

    /** FEATURES §30: a configured AUDIO asset is loaded once and played as the key sound (system click until loaded). */
    @Test fun feedbackSoundAssetLoadsAndPlays() {
        val platform = dev.mollikey.app.ime.AndroidPlatform(ctx, repo, null, { null }, { null })
        val chime = Asset("audio-chime", AssetType.AUDIO, "audio/wav", "builtin/chime.wav")
        try {
            if (silenced()) {
                // Silent or vibrate: no key sound and no system click either; every sound is reported as handled.
                var handled = false
                inst.runOnMainSync { handled = platform.playFeedbackSound(chime) && platform.playFeedbackSound(Asset("missing", AssetType.AUDIO, "audio/wav", "builtin/does-not-exist.wav")) }
                assertTrue("silenced: handled without a sound", handled)
                assertNull("silenced: nothing played", TestHooks.lastFeedbackSound(platform))
                return
            }
            var played = false
            inst.runOnMainSync { played = platform.playFeedbackSound(chime) }
            if (!played) waitFor("feedback sound to load and play") { platform.playFeedbackSound(chime) }
            val broken = Asset("missing", AssetType.AUDIO, "audio/wav", "builtin/does-not-exist.wav")
            var ok = true
            inst.runOnMainSync { ok = platform.playFeedbackSound(broken) }
            assertTrue("an unplayable asset must report failure so the system click plays", !ok)
        } finally { inst.runOnMainSync { platform.release() } }
    }

    /**
     * FEATURES §49: ExtendSelection moves only the extent, never the anchor, with the field's own semantics, in a real
     * multi-line EditText. `selectionStart` is the anchor and `selectionEnd` the extent (it may be before the anchor).
     */
    /** A keyboard of ExtendSelection keys (⇧← ⇧→ ⇧↑ ⇧↓ ⇧⇤ ⇧⇥), a SelectAll key ("ALL") and ⌫. */
    private fun activateSelectionKeyboard() {
        val ws = Templates.workspace()
        val keys = listOf(CursorDirection.LEFT to "⇧←", CursorDirection.RIGHT to "⇧→", CursorDirection.UP to "⇧↑",
            CursorDirection.DOWN to "⇧↓", CursorDirection.START to "⇧⇤", CursorDirection.END to "⇧⇥")
        val buttons = keys.map { (d, label) ->
            Button("sel-${d.name.lowercase()}", presentation = Presentation(label), bindings = listOf(Binding(Trigger.TAP, "extend-${d.name.lowercase()}")))
        } + Button("sel-all", presentation = Presentation("ALL"), bindings = listOf(Binding(Trigger.TAP, "select-all")))
        val selWs = ws.copy(
            keyboards = ws.keyboards + Keyboard("selection-test", "Selection test", listOf("selection-test")),
            layouts = ws.layouts + Layout("selection-test", rows = 1, columns = buttons.size + 1),
            groups = ws.groups + Group("selection-test", layoutId = "selection-test",
                placements = buttons.mapIndexed { i, b -> Placement(b.id, 0, i) } + Placement("delete", 0, buttons.size)),
            buttons = ws.buttons + buttons,
            effects = ws.effects + keys.map { (d, _) -> Effect.ExtendSelection("extend-${d.name.lowercase()}", d) } + Effect.SelectAll("select-all"),
        )
        repo.config.saveDraftJson(Codec.encode(selWs)); assertTrue(repo.config.activate() is ActivateResult.Activated)
    }

    @Test fun selectionExtendsFromItsAnchorWithRealSemantics() {
        activateSelectionKeyboard()
        open("selection-test")
        fun select(anchor: Int, extent: Int) { scenario.onActivity { it.editor.setText("abc\ndef"); it.editor.setSelection(anchor, extent) }; inst.waitForIdleSync() }
        fun sel(): Pair<Int, Int> { var r = -1 to -1; scenario.onActivity { r = it.editor.selectionStart to it.editor.selectionEnd }; return r }

        // Collapsed cursor at the end: each step moves the extent; the anchor stays at 7.
        select(7, 7)
        tap("⇧←"); assertEquals("starts a selection", 7 to 6, sel())
        tap("⇧←"); assertEquals(7 to 5, sel())
        tap("⇧↑"); assertEquals("up by line, same column", 7 to 1, sel())
        tap("⇧⇤"); assertEquals("to the start of the whole text", 7 to 0, sel())
        tap("⇧⇥"); assertEquals("to the end: collapses onto the anchor", 7 to 7, sel())

        // Existing forward selection grows at its extent.
        select(1, 3)
        tap("⇧→"); assertEquals(1 to 4, sel())
        // Existing reversed selection (extent before anchor) keeps its anchor too.
        select(3, 1)
        tap("⇧←"); assertEquals(3 to 0, sel())
        tap("⇧←"); assertEquals("at the document boundary nothing moves", 3 to 0, sel())
        var focused = false; scenario.onActivity { focused = it.editor.hasFocus() }
        assertTrue("the boundary never moves focus to another field", focused)
        // Down by line in a multi-line field.
        select(1, 1)
        tap("⇧↓"); assertEquals(1 to 5, sel())

        tap("ALL")
        val all = sel(); assertEquals(0 to 7, minOf(all.first, all.second) to maxOf(all.first, all.second))
        assertEquals("selection never changes the text", "abc\ndef", text())
    }

    /**
     * Selection belongs to the field being edited: an anchor made in field A never survives into field B, A is left
     * untouched, and focus stays in B.
     */
    @Test fun selectionAfterSwitchingFieldsActsOnlyOnTheNewField() {
        activateSelectionKeyboard()
        open("selection-test")
        scenario.onActivity { it.editor.setText("abc\ndef"); it.editor.setSelection(7, 5) }
        inst.waitForIdleSync()
        scenario.onActivity { it.second.setText("hello"); it.second.setSelection(5); it.focus(it.second) }
        waitFor("the IME to serve the second field") {
            var ok = false; scenario.onActivity { ok = it.second.hasFocus() }
            ok && TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "⇧←") } != null
        }
        settle()
        fun a(): Triple<String, Int, Int> { var r = Triple("", -1, -1); scenario.onActivity { r = Triple(it.editor.text.toString(), it.editor.selectionStart, it.editor.selectionEnd) }; return r }
        fun b(): Pair<Int, Int> { var r = -1 to -1; scenario.onActivity { r = it.second.selectionStart to it.second.selectionEnd }; return r }

        // Leaving A may normalise its selection's direction (the host's focus handling, before any key is used);
        // what matters is that the range survives and nothing done in B changes A afterwards.
        val aAfterSwitch = a()
        assertEquals("A keeps its text and selected range", Triple("abc\ndef", 5, 7),
            Triple(aAfterSwitch.first, minOf(aAfterSwitch.second, aAfterSwitch.third), maxOf(aAfterSwitch.second, aAfterSwitch.third)))
        tap("⇧←"); assertEquals("B's own cursor is the anchor, not A's", 5 to 4, b())
        tap("⇧←"); assertEquals(5 to 3, b())
        tap("⇧→"); assertEquals(5 to 4, b())
        assertEquals("nothing done in B changes A", aAfterSwitch, a())
        var focusB = false; scenario.onActivity { focusB = it.second.hasFocus() }
        assertTrue("focus stays in B", focusB)
        var textB = ""; scenario.onActivity { textB = it.second.text.toString() }
        assertEquals("hello", textB)
    }

    // --- Undo / redo: host editor commands (FEATURES §50, D32) ---------------------------------------------------

    /** Letters a, b, c, x, y, ⌫, "↶" (UNDO) and "↷" (REDO). */
    private fun openHistoryKeyboard() {
        val ws = Templates.workspace()
        val letters = listOf("a", "b", "c", "x", "y")
        val buttons = listOf(Button("hist-undo", presentation = Presentation("↶"), bindings = listOf(Binding(Trigger.TAP, "undo"))),
            Button("hist-redo", presentation = Presentation("↷"), bindings = listOf(Binding(Trigger.TAP, "redo"))))
        val histWs = ws.copy(
            // The letter keys have Shift/Caps-lock variants, so the keyboard must declare those states (VAL-008).
            keyboards = ws.keyboards + Keyboard("history-test", "History test", listOf("history-test"),
                stateIds = ws.keyboards.first { it.id == "english" }.stateIds),
            layouts = ws.layouts + Layout("history-test", rows = 1, columns = letters.size + 3),
            groups = ws.groups + Group("history-test", layoutId = "history-test",
                placements = letters.mapIndexed { i, l -> Placement("key-$l", 0, i) } +
                    listOf(Placement("delete", 0, letters.size), Placement("hist-undo", 0, letters.size + 1), Placement("hist-redo", 0, letters.size + 2))),
            buttons = ws.buttons + buttons,
            effects = ws.effects + Effect.EditorAction("undo", EditorActionKind.UNDO) + Effect.EditorAction("redo", EditorActionKind.REDO),
        )
        repo.config.saveDraftJson(Codec.encode(histWs)); assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("history-test")
    }

    private fun editorText(): String = text()
    private fun secondText(): String { var t = ""; scenario.onActivity { t = it.second.text.toString() }; return t }

    /** Press [label] until the text stops changing (at most 10 times); returns the texts seen after each press. */
    private fun pressUntilStable(label: String, read: () -> String): List<String> {
        val seen = mutableListOf<String>()
        repeat(10) {
            val before = read(); tap(label); val after = read(); seen += after
            if (after == before) return seen
        }
        return seen
    }

    @Test fun undoAndRedoUseTheHostHistoryToItsEnds() {
        openHistoryKeyboard()
        type("abc")
        assertEquals("abc", editorText())
        val undone = pressUntilStable("↶", ::editorText)
        assertEquals("repeated undo reaches the start of history", "", undone.last())
        assertTrue("each undo step removes text: $undone", undone.zipWithNext().all { (a, b) -> b.length <= a.length })
        assertEquals("undo at the start of history changes nothing and does not crash", "", editorText().also { tap("↶") }.let { editorText() })
        val redone = pressUntilStable("↷", ::editorText)
        assertEquals("repeated redo restores everything", "abc", redone.last())
        tap("↷"); assertEquals("redo at the end of history changes nothing", "abc", editorText())
        assertNull("the host accepted every request, so no refusal was shown", TestHooks.ime()?.let(TestHooks::lastNotice))
    }

    @Test fun undoRestoresDeletedAndReplacedText() {
        openHistoryKeyboard()
        type("abc"); tap("⌫")
        assertEquals("ab", editorText())
        tap("↶"); assertEquals("the deleted character is restored", "abc", editorText())
        scenario.onActivity { it.editor.setSelection(0, 2) }; inst.waitForIdleSync()
        tap("x")
        assertEquals("xc", editorText())
        tap("↶"); assertEquals("the replaced range is restored", "abc", editorText())
    }

    @Test fun aNewEditInvalidatesRedo() {
        openHistoryKeyboard()
        type("abc"); pressUntilStable("↶", ::editorText)
        type("x")
        tap("↷")
        assertEquals("host behaviour: redo history was discarded by the new edit", "x", editorText())
    }

    @Test fun undoAfterSwitchingFieldsActsOnlyOnTheNewField() {
        openHistoryKeyboard()
        type("abc")
        scenario.onActivity { it.focus(it.second) }
        waitFor("the IME to serve the second field") { var ok = false; scenario.onActivity { ok = it.second.hasFocus() }; ok }
        settle()
        type("xy")
        assertEquals("xy", secondText())
        pressUntilStable("↶", ::secondText)
        assertEquals("", secondText())
        assertEquals("the first field keeps its text", "abc", editorText())
    }

    /**
     * A different editor implementation (Compose), characterised as **working**: for a known undoable edit, undo must
     * actually change the text and redo must restore it. "Accepted but nothing undone" fails this test; that is how the
     * earlier context-menu route was rejected (the Compose field accepted it and did nothing).
     */
    @Test fun composeFieldUndoAndRedoActuallyWork() {
        openHistoryKeyboard()
        scenario.onActivity { it.focusCompose() }
        var state: androidx.compose.foundation.text.input.TextFieldState? = null
        scenario.onActivity { state = it.composeText }
        waitFor("the IME to serve the Compose field") { TestHooks.ime()?.let(TestHooks::currentSession) != null && run { var f = false; scenario.onActivity { f = !it.editor.hasFocus() && !it.second.hasFocus() }; f } }
        settle()
        type("abc")
        fun composeText(): String { var t = ""; inst.runOnMainSync { t = state!!.text.toString() }; return t }
        assertEquals("abc", composeText())
        val undone = pressUntilStable("↶", ::composeText)
        assertTrue("undo must actually remove typed text, not merely be accepted: $undone", undone.first().length < 3 && "abc".startsWith(undone.first()))
        assertEquals("", undone.last())
        assertEquals("redo restores the text", "abc", pressUntilStable("↷", ::composeText).last())
        assertNull("no refusal was needed", TestHooks.ime()?.let(TestHooks::lastNotice))
    }

    /**
     * A popup too tall to fit above or below its anchor must overlap it. Releasing the long-press in place must
     * still type nothing and keep the popup open: the anchor wins over any popup key under the finger (INT-004).
     * Deterministic version of an intermittent API 36 failure of `longPressReleaseInPlace…`.
     */
    @Test fun releaseOnTheAnchorNeverSelectsAnOverlappingPopupKey() {
        val ws = Templates.workspace()
        val popupKeys = (1..5).map { i -> Button("tall-$i", presentation = Presentation("#$i"), bindings = listOf(Binding(Trigger.TAP, "tall-commit-$i"))) }
        val anchor = Button("tall-anchor", presentation = Presentation("⚓"),
            bindings = listOf(Binding(Trigger.TAP, "tall-commit-a"), Binding(Trigger.LONG_PRESS, "tall-show")))
        val tallWs = ws.copy(
            keyboards = ws.keyboards + Keyboard("tall-popup-test", "Tall popup test", listOf("tall-main")),
            layouts = ws.layouts + Layout("tall-main", rows = 4, columns = 2) + Layout("tall-popup", rows = 5, columns = 1, padding = 6f),
            groups = ws.groups + Group("tall-main", layoutId = "tall-main", placements = listOf(Placement("tall-anchor", 0, 0), Placement("delete", 0, 1))) +
                Group("tall-popup", layoutId = "tall-popup", placements = popupKeys.mapIndexed { i, b -> Placement(b.id, i, 0) }),
            buttons = ws.buttons + anchor + popupKeys,
            effects = ws.effects + Effect.CommitText("tall-commit-a", "a") + Effect.ShowPopup("tall-show", "tall-popup") +
                (1..5).map { Effect.CommitText("tall-commit-$it", "$it") },
        )
        repo.config.saveDraftJson(Codec.encode(tallWs)); assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("tall-popup-test")
        val (x, y) = center("⚓"); val t = SystemClock.uptimeMillis()
        val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, x, y, t); SystemClock.sleep(800)                              // the hold is the gesture
        assertTrue("precondition: the popup overlaps its anchor", TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "#1") } != null)
        inject(MotionEvent.ACTION_UP, x, y, t)
        awaitTouchHandled(n)
        assertEquals("releasing on the anchor types nothing", "", text())
        var popup: String? = null; inst.runOnMainSync { popup = TestHooks.ime()?.let(TestHooks::currentSession)?.state?.popupGroupId }
        assertEquals("the popup stays open for a tap", "tall-popup", popup)
        tap("#2")
        assertEquals("2", text())
    }

    // --- Clipboard v1: host editor commands; MolliKey never reads the clipboard (D33) --------------------------------

    private fun openClipboardKeyboard() {
        val ws = Templates.workspace()
        val kinds = listOf(EditorActionKind.COPY, EditorActionKind.CUT, EditorActionKind.PASTE)
        val clipWs = ws.copy(
            keyboards = ws.keyboards + Keyboard("clipboard-test", "Clipboard test", listOf("clipboard-test")),
            layouts = ws.layouts + Layout("clipboard-test", rows = 1, columns = kinds.size + 1),
            groups = ws.groups + Group("clipboard-test", layoutId = "clipboard-test",
                placements = kinds.mapIndexed { i, k -> Placement("clip-${k.name.lowercase()}", 0, i) } + Placement("delete", 0, kinds.size)),
            buttons = ws.buttons + kinds.map { k -> Button("clip-${k.name.lowercase()}", presentation = Presentation(k.name), bindings = listOf(Binding(Trigger.TAP, "clip-${k.name.lowercase()}-fx"))) },
            effects = ws.effects + kinds.map { k -> Effect.EditorAction("clip-${k.name.lowercase()}-fx", k) },
        )
        repo.config.saveDraftJson(Codec.encode(clipWs)); assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("clipboard-test")
    }

    /** Test-side clipboard access only (the test host is the foreground app); production code never does this. */
    private val clipboard get() = ctx.getSystemService(android.content.ClipboardManager::class.java)
    private fun setClip(text: String) { inst.runOnMainSync { clipboard.setPrimaryClip(android.content.ClipData.newPlainText("test", text)) } }
    private fun clip(): String? { var t: String? = null; inst.runOnMainSync { t = clipboard.primaryClip?.getItemAt(0)?.text?.toString() }; return t }
    @Test fun appCompletionsCommitOriginalMetadataAndExpireOnSensitiveRestart() {
        open("english")
        onHost {
            it.editor.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE
            it.editor.requestFocus()
            it.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(it.editor)
        }
        settle()
        val completion = android.view.inputmethod.CompletionInfo(72819L, 7, "mollihostvalue", "App choice")
        onHost { it.getSystemService(android.view.inputmethod.InputMethodManager::class.java).displayCompletions(it.editor, arrayOf(completion)) }
        waitFor("host completion displayed") { "App choice" in bar() }
        // The callback can re-offer the same object references. Its new lifetime must get fresh click actions.
        inst.runOnMainSync {
            TestHooks.ime()!!.onDisplayCompletions(arrayOf(completion))
            TestHooks.ime()!!.onDisplayCompletions(arrayOf(completion))
        }
        tapStrip("App choice")
        waitFor("host completion committed through its own API") { text() == "mollihostvalue" }
        onHost { host ->
            assertEquals(72819L, host.committedCompletion?.id)
            assertEquals(7, host.committedCompletion?.position)
            assertEquals("App choice", host.committedCompletion?.label?.toString())
            host.getSystemService(android.view.inputmethod.InputMethodManager::class.java).displayCompletions(host.editor,
                arrayOf(android.view.inputmethod.CompletionInfo(2L, 1, "stale", "Stale choice")))
        }
        waitFor("second completion") { "Stale choice" in bar() }
        onHost {
            it.editor.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            it.editor.setSelection(it.editor.text.length)
            it.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(it.editor)
        }
        waitFor("completion removed after password restart") { "Stale choice" !in bar() }
        tap("a"); waitFor("password remains literal") { text() == "mollihostvaluea" }
        onHost { assertEquals("old completion was not committed", 72819L, it.committedCompletion?.id) }
    }

    private fun onHost(block: (TestHostActivity) -> Unit) { scenario.onActivity(block); inst.waitForIdleSync() }
    private fun focusAndWait(pick: (TestHostActivity) -> android.view.View) {
        onHost { it.focus(pick(it)) }
        waitFor("focus to move") { var ok = false; scenario.onActivity { ok = pick(it).hasFocus() }; ok }
        settle()
    }

    @UsesDeviceClipboard
    @Test fun copyTakesTheExactSelectionInEitherDirectionAndPasteInsertsIt() {
        openClipboardKeyboard()
        setClip("sentinel")
        onHost { it.editor.setText("abc\ndef"); it.editor.setSelection(2, 5) }     // forward, across the line break
        tap("COPY")
        assertEquals("copy takes exactly the selection", "c\nd", clip())
        assertEquals("copy never changes the text", "abc\ndef", text())
        setClip("sentinel")
        onHost { it.editor.setSelection(5, 2) }                                  // reversed
        tap("COPY")
        assertEquals("c\nd", clip())
        onHost { it.editor.setSelection(7) }
        tap("PASTE")
        assertEquals("paste inserts the clipboard text exactly", "abc\ndefc\nd", text())
    }

    @UsesDeviceClipboard
    @Test fun cutRemovesTheSelectionAndPasteRestoresItInAnotherField() {
        openClipboardKeyboard()
        onHost { it.editor.setText("hello world"); it.editor.setSelection(0, 6) }
        tap("CUT")
        assertEquals("world", text())
        assertEquals("hello ", clip())
        onHost { it.second.setText("") }
        focusAndWait { it.second }
        tap("PASTE")
        var second = ""; scenario.onActivity { second = it.second.text.toString() }
        assertEquals("hello ", second)
        assertEquals("the first field is untouched by the paste", "world", text())
    }

    @UsesDeviceClipboard
    @Test fun collapsedSelectionCopiesAndCutsNothing() {
        openClipboardKeyboard()
        setClip("keep")
        onHost { it.editor.setText("abc"); it.editor.setSelection(1) }
        tap("COPY"); tap("CUT")
        assertEquals("keep", clip())
        assertEquals("abc", text())
    }

    @UsesDeviceClipboard
    @Test fun composeFieldCopyCutAndPasteActuallyWork() {
        openClipboardKeyboard()
        var state: androidx.compose.foundation.text.input.TextFieldState? = null
        scenario.onActivity { state = it.composeText; it.focusCompose() }
        waitFor("the Compose field to be served") { var f = false; scenario.onActivity { f = !it.editor.hasFocus() && !it.second.hasFocus() && !it.locked.hasFocus() }; f }
        settle()
        fun composeText(): String { var t = ""; inst.runOnMainSync { t = state!!.text.toString() }; return t }
        fun select(a: Int, b: Int) { inst.runOnMainSync { state!!.edit { selection = androidx.compose.ui.text.TextRange(a, b) } }; awaitImeSelection(a, b) }
        inst.runOnMainSync { state!!.edit { replace(0, length, "abcd") } }
        setClip("sentinel")
        select(1, 3); tap("COPY")
        assertEquals("bc", clip()); assertEquals("abcd", composeText())
        select(0, 2); tap("CUT")
        assertEquals("ab", clip()); assertEquals("cd", composeText())
        select(2, 2); tap("PASTE")
        assertEquals("cdab", composeText())
    }

    /** The host's own protection holds: a password's text can't leave through copy or cut. Paste into it works. */
    @UsesDeviceClipboard
    @Test fun passwordFieldNeverYieldsItsTextToTheClipboard() {
        openClipboardKeyboard()
        onHost { it.password.setText("secret") }
        focusAndWait { it.password }
        onHost { it.password.setSelection(0, 6) }
        setClip("sentinel")
        tap("COPY"); tap("CUT")
        assertEquals("the password never reaches the clipboard", "sentinel", clip())
        var pw = ""; scenario.onActivity { pw = it.password.text.toString() }
        assertEquals("secret", pw)
        tap("PASTE")
        scenario.onActivity { pw = it.password.text.toString() }
        assertEquals("paste into a password field is the host's to allow", "sentinel", pw)
    }

    /** A host that refuses clipboard operations: nothing changes, nothing crashes, and the keyboard never does it itself. */
    @UsesDeviceClipboard
    @Test fun refusingHostChangesNothing() {
        openClipboardKeyboard()
        onHost { it.locked.setText("abc") }
        focusAndWait { it.locked }
        onHost { it.locked.setSelection(0, 3) }
        setClip("sentinel")
        tap("COPY"); tap("CUT"); tap("PASTE")
        var locked = ""; scenario.onActivity { locked = it.locked.text.toString() }
        assertEquals("abc", locked)
        assertEquals("sentinel", clip())
    }

    /**
     * FEATURES §60, D34: author → export → import into a configuration where ids collide → validate → activate → the
     * running keyboard behaves like the exported one, and the existing keyboard is unchanged.
     */
    @Test fun exportedKeyboardImportsWithRenamingAndTypesInTheRunningIme() {
        val exported = repo.config.exportKeyboard("english") as dev.mollikey.core.config.ExportResult.Exported
        // The author then changes their own English keyboard: 'a' now types "å". The package still says "a".
        assertTrue(repo.config.edit { ws -> ws.copy(effects = ws.effects.map { if (it is Effect.SendInputToken && it.token == "a") it.copy(token = "å") else it }) }
            is dev.mollikey.core.config.EditResult.Applied)
        val generationBefore = repo.config.active().generation
        val imported = repo.config.importKeyboard(exported.json) as dev.mollikey.core.config.ImportResult.Imported
        assertTrue("ids collided, so some were renamed", imported.renamed > 0)
        assertNotEquals("english", imported.keyboardId)
        assertEquals("import never activates", generationBefore, repo.config.active().generation)
        assertTrue(repo.config.activate() is ActivateResult.Activated)

        open(imported.keyboardId)
        type("a")
        assertEquals("the imported keyboard behaves as exported", "a", text())
        scenario.close()
        open("english")
        type("a")
        assertEquals("the existing keyboard keeps its own change", "å", text())
    }

    /** Visual editor, interaction slice: a long-press added through the editor's command works in the running IME. */
    @Test fun anInteractionAddedInTheEditorWorksInTheRunningIme() {
        val effect = dev.mollikey.core.semantics.EffectSemantics.types.single { it.name == "CommitText" }
            .let { dev.mollikey.core.semantics.EffectSemantics.build(it, mapOf("text" to "qq"))!! }
        assertTrue(repo.config.setInteractionBinding("key-q", Trigger.LONG_PRESS, effect) is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("english")
        val (x, y) = center("q"); val t = SystemClock.uptimeMillis(); val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, x, y, t); SystemClock.sleep(800); inject(MotionEvent.ACTION_UP, x, y, t)   // the hold is the gesture
        awaitTouchHandled(n)
        tap("q")
        assertEquals("long-press types its text, and tap still types q", "qqq", text())
    }

    /**
     * Visual editor slice 2, completion test: create a keyboard → choose groups → choose the start → language →
     * feedback → theme → states → validate → activate → the real IME opens in the chosen starting group and types.
     */
    @Test fun aKeyboardBuiltWithTheEditorCommandsOpensWhereChosenInTheRunningIme() {
        fun ok(r: dev.mollikey.core.config.EditResult) = r as? dev.mollikey.core.config.EditResult.Applied ?: error("not applied: $r")
        val id = ok(repo.config.createKeyboard("Test pad", "symbols")).createdId!!
        ok(repo.config.addStateToKeyboard(id, "case")); ok(repo.config.addStateToKeyboard(id, "caps-lock"))
        ok(repo.config.addGroupToKeyboard(id, "latin"))
        ok(repo.config.setInitialGroup(id, "latin"))
        ok(repo.config.setLanguageProfile(id, "en")); ok(repo.config.setFeedbackProfile(id, "standard")); ok(repo.config.setTheme(id, "high-contrast"))
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        open(id)
        var group: String? = null; inst.runOnMainSync { group = TestHooks.ime()?.let(TestHooks::currentSession)?.state?.groupId }
        assertEquals("opens in the chosen starting group", "latin", group)
        type("hi")
        assertEquals("hi", text())
        tap("?123")
        inst.runOnMainSync { group = TestHooks.ime()?.let(TestHooks::currentSession)?.state?.groupId }
        assertEquals("its other group is reachable", "symbols", group)
    }

    /**
     * Visual editor slice 3, completion test: create a group on a new 2×3 layout → place keys → move → resize → remove →
     * assign to a keyboard → activate → the real IME renders exactly the authored geometry (spans, alignment, rows).
     */
    @Test fun aGroupAuthoredWithCommandsRendersWithTheAuthoredGeometry() {
        fun ok(r: dev.mollikey.core.config.EditResult) = r as? dev.mollikey.core.config.EditResult.Applied ?: error("not applied: $r")
        val c = repo.config
        val layout = ok(c.createLayout(2, 3)).createdId!!
        val group = ok(c.createGroup("Pad", layout, "key-a")).createdId!!
        ok(c.addPlacement(group, "key-b", 0, 1)); ok(c.addPlacement(group, "space", 1, 0, columnSpan = 3))
        ok(c.movePlacement(group, 0, 1, 0, 2))           // b → column 3
        ok(c.resizePlacement(group, 0, 0, 1, 2))         // a → two columns wide
        ok(c.removePlacement(group, 0, 2))               // b removed
        ok(c.addPlacement(group, "key-c", 0, 2))         // c in its place
        ok(c.resizePlacement(group, 1, 0, 1, 2))         // space → two columns, making room
        ok(c.addPlacement(group, "delete", 1, 2))        // ⌫ (the test harness waits for it) beside the space
        val kb = ok(c.createKeyboard("Pad keyboard", group, declareNeededStates = true)).createdId!!
        assertTrue(c.activate() is ActivateResult.Activated)
        open(kb)
        var a: android.graphics.RectF? = null; var cc: android.graphics.RectF? = null; var space: android.graphics.RectF? = null; var del: android.graphics.RectF? = null
        inst.runOnMainSync { val s = TestHooks.ime()!!; a = TestHooks.keyBounds(s, "a"); cc = TestHooks.keyBounds(s, "c"); space = TestHooks.keyBounds(s, "space"); del = TestHooks.keyBounds(s, "⌫") }
        val tol = 2f
        val cell = cc!!.width(); val gap = cc!!.left - a!!.right
        assertTrue("a column gap exists: $gap", gap > 0f)
        assertEquals("a spans two columns", 2 * cell + gap, a!!.width(), tol)
        assertEquals("space spans two columns", 2 * cell + gap, space!!.width(), tol)
        assertEquals("same row, same top", a!!.top, cc!!.top, tol)
        assertTrue("space is on the second row", space!!.top > a!!.bottom)
        assertEquals("left edges align across rows", a!!.left, space!!.left, tol)
        assertEquals("right edges align across rows", cc!!.right, del!!.right, tol)
        assertEquals("cells are square on the grid: c and ⌫ have the same width", cell, del!!.width(), tol)
        tap("a"); tap("space"); tap("c")
        assertEquals("a c", text())
    }

    /**
     * Reading order follows the layout's direction. Columns are logical (from the layout's start edge): in the RTL
     * Arabic layout column 0 is drawn at the right. So the order screen readers traverse a row (placement order) must
     * run right to left on screen there, and left to right in the LTR Latin layout.
     */
    @Test fun screenReaderOrderFollowsTheLayoutDirection() {
        fun firstRowLefts(): List<Int> {
            val nodes = a11yNodes().map { (_, n) -> android.graphics.Rect().also(n::getBoundsInScreen) }
            val top = nodes.minOf { it.top }
            return nodes.filter { it.top == top }.map { it.left }
        }
        open("arabic")
        val rtl = firstRowLefts()
        assertTrue("RTL: traversal runs right to left on screen: $rtl", rtl.size > 3 && rtl.zipWithNext().all { (a, b) -> b < a })
        scenario.close()
        open("english")
        val ltr = firstRowLefts()
        assertTrue("LTR: traversal runs left to right on screen: $ltr", ltr.size > 3 && ltr.zipWithNext().all { (a, b) -> b > a })
    }

    /**
     * Visual editor slice 4, certification: a key created with the editor's commands goes text → icon → image, gets a
     * style profile with one sparse override and a per-key feedback override (other feedback inherited), and the real
     * IME then shows the override colour, reads the right accessibility label, speaks only for that key, and types.
     */
    @Test fun aButtonEditedWithTheEditorCommandsRendersSpeaksAndTypes() {
        fun ok(r: dev.mollikey.core.config.EditResult) = r as? dev.mollikey.core.config.EditResult.Applied ?: error("not applied: $r")
        val c = repo.config
        val key = ok(c.createButton("Hi")).createdId!!
        ok(c.setInteractionBinding(key, Trigger.TAP, Effect.CommitText("", "hi")))
        ok(c.setButtonPresentation(key, "", "img-help", "", "Ask for help"))         // icon only, described
        ok(c.setButtonPresentation(key, "Water", "", "img-water", ""))              // image + visible text
        ok(c.setButtonStyleProfile(key, "accent-key"))
        ok(c.setButtonStyleOverride(key, StyleProperties(background = "#FF8B0000")))
        ok(c.setButtonFeedbackOverride(key, FeedbackProfile(speak = true)))
        val layout = ok(c.createLayout(1, 4)).createdId!!
        val group = ok(c.createGroup("Button test", layout, key)).createdId!!
        ok(c.resizePlacement(group, 0, 0, 1, 3))
        ok(c.addPlacement(group, "delete", 0, 3))
        val kb = ok(c.createKeyboard("Button test", group, declareNeededStates = true)).createdId!!
        assertTrue(c.activate() is ActivateResult.Activated)
        open(kb)

        // Accessibility: the effective label is the visible text (no description needed when text is shown).
        assertTrue("spoken as Water", a11yNodes().any { (_, n) -> n.contentDescription == "Water" })
        // Rendered appearance: the override colour fills the key's top strip (above the image and label).
        var bounds: android.graphics.RectF? = null; var centre: Pair<Float, Float>? = null
        inst.runOnMainSync { val s = TestHooks.ime()!!; bounds = TestHooks.keyBounds(s, "Water"); centre = TestHooks.keyCenterOnScreen(s, "Water") }
        val b = bounds!!; val dx = centre!!.first - b.centerX(); val dy = centre!!.second - b.centerY()
        // The composited frame can trail the window's logical position by a frame or two after the show animation, so
        // wait for the rendered pixel itself (it fails if the colour never appears).
        // Polled off the main thread, which renders the IME.
        var px = 0; val until = SystemClock.uptimeMillis() + 5000
        do {
            px = ui.takeScreenshot().getPixel((b.centerX() + dx).toInt(), (b.top + dy + 4).toInt())
        } while (px and 0xFFFFFF != 0x8B0000 && SystemClock.uptimeMillis() < until)
        assertEquals("rendered background is the override: ${Integer.toHexString(px)}", 0x8B0000, px and 0xFFFFFF)
        // Feedback: inherited for ⌫ (no speech), overridden for this key (spoken), and the key types.
        tap("⌫")
        assertNull("inherited feedback: ⌫ is not spoken", TestHooks.ime()?.let(TestHooks::lastSpeech))
        tap("Water")
        assertEquals("the key's own feedback speaks its label", "Water", TestHooks.ime()?.let(TestHooks::lastSpeech))
        assertEquals("hi", text())
    }

    /**
     * Visual editor slice 5 (D35), certification in the real IME: a generic ONE_SHOT state and a sparse variant built
     * with the editor's commands. Big → the key renders and types X → the successful commit resets it → it renders
     * and types x. Then the same state made STICKY stays until changed.
     */
    @Test fun stateVariantsRenderTypeAndFollowTheStateLifetime() {
        fun ok(r: dev.mollikey.core.config.EditResult) = r as? dev.mollikey.core.config.EditResult.Applied ?: error("not applied: $r")
        val c = repo.config
        ok(c.createState("big", listOf("no", "yes"), "no", StateLifetime.ONE_SHOT, "no"))
        val x = ok(c.createButton("x")).createdId!!
        ok(c.setInteractionBinding(x, Trigger.TAP, Effect.CommitText("", "x")))
        val big = listOf(StateCondition("big", "yes"))
        ok(c.setVariantPresentation(x, big, "X", null, null, null))
        ok(c.setVariantBinding(x, big, Trigger.TAP, Effect.CommitText("", "X")))
        val on = ok(c.createButton("Big")).createdId!!; ok(c.setInteractionBinding(on, Trigger.TAP, Effect.SetState("", "big", "yes")))
        val off = ok(c.createButton("Small")).createdId!!; ok(c.setInteractionBinding(off, Trigger.TAP, Effect.SetState("", "big", "no")))
        val layout = ok(c.createLayout(1, 4)).createdId!!
        val group = ok(c.createGroup("State pad", layout, x)).createdId!!
        ok(c.addPlacement(group, on, 0, 1)); ok(c.addPlacement(group, off, 0, 2)); ok(c.addPlacement(group, "delete", 0, 3))
        // The group uses "big": the new keyboard declares it explicitly (the same prompt an author answers).
        val kb = ok(c.createKeyboard("State pad", group, declareNeededStates = true)).createdId!!
        assertTrue(c.activate() is ActivateResult.Activated)
        open(kb)
        fun renders(label: String): Boolean { var r = false; inst.runOnMainSync { r = TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, label) } != null }; return r }

        assertTrue(renders("x")); assertFalse(renders("X"))
        tap("Big")
        assertTrue("the variant is what the key shows", renders("X")); assertFalse(renders("x"))
        tap("X")
        assertEquals("and what it types", "X", text())
        assertTrue("one-shot: the successful commit reset it", renders("x"))
        tap("x")
        assertEquals("Xx", text())

        // The same state made sticky: it stays until something changes it.
        ok(c.setStateLifetime("big", StateLifetime.STICKY, null))
        assertTrue(c.activate() is ActivateResult.Activated)
        scenario.close(); open(kb)
        tap("Big"); tap("X"); tap("X"); tap("X")
        assertEquals("XXX", text())
        assertTrue("sticky: still on", renders("X"))
        tap("Small"); tap("x")
        assertEquals("XXXx", text())
    }

    private fun longPress(label: String, holdMs: Long = 800L) {
        val (x, y) = center(label); val t = SystemClock.uptimeMillis(); val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, x, y, t)
        SystemClock.sleep(holdMs); inst.waitForIdleSync()
        inject(MotionEvent.ACTION_UP, x, y, t)
        awaitTouchHandled(n)
    }

    @Test fun englishShiftLongPressCapsLockAndTapUnlockProducesExactSequence() {
        open("english")
        tap("a")
        tap("⇧")
        waitFor("temporary uppercase Shift, on") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "Shift, on") } != null }
        tap("B"); tap("c")
        longPress("⇧")
        waitFor("Caps lock, on") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "⇪") } != null }
        assertTrue(a11yNodes().any { (_, n) -> n.contentDescription == "Caps lock, on" })
        tap("D"); tap("E")
        tap("⇪")
        waitFor("Shift unlocked") {
            TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "Shift") } != null &&
                TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "f") } != null
        }
        tap("f")
        assertEquals("aBcDEf", text())
    }

    @Test fun lockingFromTemporaryUppercaseThenUnlockingBeforeTypingRestoresLowercase() {
        open("english")
        tap("⇧")
        waitFor("Shift, on") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "Shift, on") } != null }
        longPress("⇧")
        waitFor("Caps lock, on") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "⇪") } != null }
        tap("⇪")
        waitFor("lowercase restored before typing") {
            TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "Shift") } != null &&
                TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "a") } != null
        }
        tap("a")
        assertEquals("a", text())
    }

    @Test fun authoredDoubleTapShiftBindingStillLocksCapsOnLegacyKeyboard() {
        val stock = Templates.workspace()
        val shift = stock.buttons.single { it.id == "shift" }
        val legacyShift = shift.copy(
            bindings = shift.bindings.filter { it.trigger != Trigger.LONG_PRESS } + Binding(Trigger.DOUBLE_TAP, "caps-on"),
            stateVariants = shift.stateVariants.map { v ->
                v.copy(bindings = v.bindings?.map { b ->
                    if (b.effectId == "latin-shift-unlock-reset") b.copy(effectId = "caps-off") else b
                })
            },
        )
        val legacyWs = stock.copy(
            buttons = stock.buttons.map { if (it.id == "shift") legacyShift else it },
            effects = stock.effects + listOf(
                Effect.SetState("caps-on", "caps-lock", "on"),
                Effect.SetState("caps-off", "caps-lock", "off"),
            ),
            editedBuiltIns = (stock.editedBuiltIns + "BUTTON:shift").distinct(),
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(legacyWs)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        open("english")

        val (x, y) = center("⇧")
        val before = touchesFinished()
        val t1 = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, x, y, t1, t1, sync = false)
        SystemClock.sleep(20)
        inject(MotionEvent.ACTION_UP, x, y, t1, t1 + 20, sync = false)
        SystemClock.sleep(60)
        val t2 = t1 + 80
        inject(MotionEvent.ACTION_DOWN, x, y, t2, t2, sync = false)
        SystemClock.sleep(20)
        inject(MotionEvent.ACTION_UP, x, y, t2, t2 + 20, sync = true)
        awaitTouchHandled(before)

        waitFor("double-tap Caps lock, on") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "⇪") } != null }
        tap("A"); tap("B")
        tap("⇪")
        waitFor("lowercase after unlock") { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "c") } != null }
        tap("c")
        assertEquals("ABc", text())
    }

    @Test fun authoredSetKeyboardKeySwitchesImeLiveAndKeepsDraftUnchanged() {
        assertTrue(repo.config.setInteractionBinding("key-z", Trigger.LONG_PRESS, Effect.SetKeyboard("", "chinese-pinyin"))
            is dev.mollikey.core.config.EditResult.Applied)
        assertTrue(repo.config.activate() is ActivateResult.Activated)
        val draftBeforeUse = repo.config.draftJson()
        open("english")
        type("hi")
        longPress("z")
        waitFor("switched to chinese-pinyin") {
            TestHooks.ime()?.let(TestHooks::currentSession)?.keyboard?.id == "chinese-pinyin" &&
                TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "n") } != null
        }
        settle()
        type("ni")
        waitFor("candidate 你") { TestHooks.ime()?.let { TestHooks.candidateCenterOnScreen(it, "你") } != null }
        tapStrip("你")
        waitFor("hi你 committed") { text() == "hi你" }
        assertEquals("chinese-pinyin", repo.selectedKeyboardId)
        assertEquals("switching keyboards must not mutate draft (RUN-001)", draftBeforeUse, repo.config.draftJson())
    }

    @Test fun toolsPanelKeyboardSwitcherChangesActiveKeyboardLive() {
        open("english")
        waitFor("More tool in bar", 5000) { "More" in bar() }
        tapStrip("More")
        var chip: Pair<Float, Float>? = null
        waitFor("Français keyboard chip in ToolsPanel", 5000) {
            chip = TestHooks.ime()?.let { TestHooks.keyboardChipCenter(it, "Français") }
            chip != null
        }
        val t = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, chip!!.first, chip!!.second, t)
        SystemClock.sleep(40)
        inject(MotionEvent.ACTION_UP, chip!!.first, chip!!.second, t)
        waitFor("switched to french and ToolsPanel closed", 5000) {
            TestHooks.ime()?.let(TestHooks::toolsPanel) == null &&
                TestHooks.ime()?.let(TestHooks::currentSession)?.keyboard?.id == "french" &&
                TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "e") } != null
        }
        settle()
        assertEquals("french", repo.selectedKeyboardId)
        val (ex, ey) = center("e"); val holdStart = SystemClock.uptimeMillis(); val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, ex, ey, holdStart)
        SystemClock.sleep(800); inst.waitForIdleSync()
        val (px, py) = center("é")
        inject(MotionEvent.ACTION_MOVE, px, py, holdStart); inject(MotionEvent.ACTION_UP, px, py, holdStart)
        awaitTouchHandled(n)
        assertEquals("é", text())
    }

    @Test fun builtInSpaceDragScrubsCursorWithoutTypingSpaceOrSwitchingIme() {
        open("english")
        scenario.onActivity { it.editor.setText("hello world"); it.editor.setSelection(11) }
        awaitImeSelection(11, 11)
        settle()
        fun cursor(): Int { var c = -1; scenario.onActivity { c = it.editor.selectionStart }; return c }
        val (x, y) = center("space")
        val density = TestHooks.keyboardView(TestHooks.ime()!!)!!.resources.displayMetrics.density
        val before = touchesFinished()
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, x, y, down, down, sync = false)
        try {
            SystemClock.sleep(30)
            inject(MotionEvent.ACTION_MOVE, x - 16f * density, y, down, down + 30, sync = false)
            SystemClock.sleep(30)
            inject(MotionEvent.ACTION_MOVE, x - 38f * density, y, down, down + 60, sync = true)
            waitFor("3 left scrub steps") { cursor() == 8 }
            inject(MotionEvent.ACTION_MOVE, x - 24f * density, y, down)
            waitFor("1 right scrub step") { cursor() == 9 }
        } finally {
            inject(MotionEvent.ACTION_UP, x - 24f * density, y, down)
        }
        awaitTouchHandled(before)
        assertEquals(9, cursor())
        assertEquals("hello world", text())
        assertTrue(TestHooks.ime()?.isInputViewShown == true)

        // Tap still commits a space at the scrubbed cursor position.
        tap("space")
        assertEquals("hello wor ld", text())
        assertEquals(10, cursor())

        // Stationary hold triggers long-press (SwitchInputMethod) without scrubbing the cursor or typing a space.
        val (sx, sy) = center("space")
        val holdDown = SystemClock.uptimeMillis()
        val beforeHold = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, sx, sy, holdDown)
        SystemClock.sleep(700)
        inject(MotionEvent.ACTION_UP, sx, sy, holdDown)
        waitFor("space hold handled or switched IME", 5000) {
            TestHooks.ime() == null ||
                ((TestHooks.ime()?.let(TestHooks::keyboardView)?.let(TestHooks::touchesFinished)) ?: 0) > beforeHold
        }
        inst.waitForIdleSync()
        assertEquals(10, cursor())
        assertEquals("hello wor ld", text())
    }

    @Test fun aacRoundedBorderHasNoOuterCornerWedgeFillLeak() {
        open("communication")
        // Give the rounded Communication tile a distinct bright red fill and thick white border so fill, border, and surface are unmistakable.
        repo.config.edit { ws ->
            val stId = "test-rounded-red-tile"
            val profiles = ws.styleProfiles.filter { it.id != stId } + dev.mollikey.core.model.StyleProfile(
                stId, name = "Red rounded tile",
                normal = dev.mollikey.core.model.StyleProperties(
                    background = "#FFD32F2F", foreground = "#FFFFFFFF",
                    borderColor = "#FFFFFFFF", borderWidthDp = 3f, cornerRadiusDp = 16f, paddingDp = 10f,
                ),
            )
            ws.copy(
                styleProfiles = profiles,
                buttons = ws.buttons.map { b -> if (b.id == "aac-yes") b.copy(styleProfileId = stId, styleOverride = null) else b },
            )
        }
        repo.config.activate().also { assertTrue(it.toString(), it is dev.mollikey.core.config.ActivateResult.Activated) }
        lateinit var laidView: dev.mollikey.app.ime.KeyboardView
        var keyBounds: android.graphics.RectF? = null
        var keyBg = 0
        var borderColor = 0
        var surfaceBg = 0
        var cornerRadiusPx = 0f
        var strokePx = 0f
        waitFor("updated red tile style active") {
            val s = TestHooks.ime()?.let(TestHooks::currentSession) ?: return@waitFor false
            val k = s.activeGroup.keys.firstOrNull { it.buttonId == "aac-yes" } ?: return@waitFor false
            s.face(k).style.background.equals("#FFD32F2F", ignoreCase = true)
        }
        inst.runOnMainSync {
            laidView = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val s = TestHooks.currentSession(TestHooks.ime()!!)!!
            val k = s.activeGroup.keys.single { it.buttonId == "aac-yes" }
            val st = s.face(k).style
            val d = laidView.resources.displayMetrics.density
            cornerRadiusPx = st.cornerRadiusDp * d
            strokePx = st.borderWidthDp * d
            keyBg = android.graphics.Color.parseColor(st.background)
            borderColor = android.graphics.Color.parseColor(st.borderColor)
            surfaceBg = android.graphics.Color.parseColor(s.activeGroup.surface.background)
            keyBounds = TestHooks.keyBounds(TestHooks.ime()!!, s.spokenLabel(k)!!)!!
        }
        val bounds = keyBounds!!
        val bmp = android.graphics.Bitmap.createBitmap(laidView.width, laidView.height, android.graphics.Bitmap.Config.ARGB_8888)
        inst.runOnMainSync { laidView.draw(android.graphics.Canvas(bmp)) }

        fun colorDist(a: Int, b: Int): Int =
            kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)) +
                kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)) +
                kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b))

        // D31 positive controls: interior padding pixel is red keyBg; top-middle border pixel is white borderColor; surfaceBg is black.
        val interior = bmp.getPixel(bounds.centerX().toInt(), (bounds.top + strokePx + 2).toInt())
        val topBorder = bmp.getPixel(bounds.centerX().toInt(), (bounds.top + strokePx / 2f).toInt().coerceAtLeast(bounds.top.toInt()))
        assertTrue("surface vs keyBg distinct", colorDist(surfaceBg, keyBg) > 150)
        assertTrue("interior matches key background (got ${Integer.toHexString(interior)} vs ${Integer.toHexString(keyBg)})", colorDist(interior, keyBg) < 30)
        assertTrue("top border matches borderColor (got ${Integer.toHexString(topBorder)} vs ${Integer.toHexString(borderColor)})", colorDist(topBorder, borderColor) < 30)

        // Scan along the 45-degree top-left corner diagonal from corner inward to interior: red keyBg must NEVER appear before white borderColor!
        val steps = (cornerRadiusPx.toInt() + strokePx.toInt() + 4).coerceAtLeast(16)
        var sawBorder = false
        for (i in 0..steps) {
            val px = (bounds.left + i).toInt().coerceIn(0, bmp.width - 1)
            val py = (bounds.top + i).toInt().coerceIn(0, bmp.height - 1)
            val c = bmp.getPixel(px, py)
            if (colorDist(c, borderColor) < 90) sawBorder = true
            if (!sawBorder) {
                val redDominance = android.graphics.Color.red(c) - maxOf(android.graphics.Color.green(c), android.graphics.Color.blue(c))
                assertTrue(
                    "corner wedge pixel at ($px,$py) step=$i leaked keyBg (${Integer.toHexString(c)} vs surface=${Integer.toHexString(surfaceBg)})",
                    redDominance <= 15 && colorDist(c, keyBg) > 250,
                )
            }
        }
        assertTrue("expected border along corner diagonal", sawBorder)
    }

    @Test fun enterAccessibilityLabelAdaptsToSearchSendAndMultilineFields() {
        fun hasVirtualNodeDesc(expected: String): Boolean {
            val view = TestHooks.ime()?.let(TestHooks::keyboardView) ?: return false
            val provider = androidx.core.view.ViewCompat.getAccessibilityDelegate(view)?.getAccessibilityNodeProvider(view) ?: return false
            val host = provider.createAccessibilityNodeInfo(android.view.View.NO_ID) ?: return false
            return (0 until host.childCount).any { id -> provider.createAccessibilityNodeInfo(id)?.contentDescription?.toString() == expected }
        }
        open("english")
        waitFor("multiline field exposes Enter") { hasVirtualNodeDesc("Enter") }
        scenario.onActivity {
            it.second.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            it.second.requestFocus()
            ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(it.second)
        }
        waitFor("search field exposes Search") { hasVirtualNodeDesc("Search") }
        scenario.onActivity {
            it.password.requestFocus()
            ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(it.password)
        }
        waitFor("send field exposes Send") { hasVirtualNodeDesc("Send") }
        scenario.onActivity {
            it.editor.requestFocus()
            ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(it.editor)
        }
        waitFor("multiline field restores Enter") { hasVirtualNodeDesc("Enter") }
    }

    @Test fun capWordsFieldCapitalizesEachWordStart() {
        open("english")
        scenario.onActivity {
            it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
            it.second.requestFocus()
            ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(it.second)
        }
        waitFor("Shift active on CAP_WORDS start") {
            TestHooks.ime()?.let(TestHooks::currentSession)?.state?.values?.get("case") == "upper"
        }
        tap("H"); type("ello")
        tap("space")
        waitFor("Shift re-activated after word separator in CAP_WORDS") {
            TestHooks.ime()?.let(TestHooks::currentSession)?.state?.values?.get("case") == "upper"
        }
        tap("W"); type("orld")
        var result = ""
        scenario.onActivity { result = it.second.text.toString() }
        assertEquals("Hello World", result)
    }

    @Test fun doubleSpaceInsertsPeriodWhenOptedInOnly() {
        open("english")
        type("hi"); tap("space"); tap("space"); type("there")
        assertEquals("hi  there", text())

        assertTrue(repo.config.setAppDoubleSpacePeriod(true) is dev.mollikey.core.config.EditResult.Applied)
        activateAndAwaitReload()
        onHost { it.second.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        focusAndWait { it.second }
        tap("H"); tap("i"); tap("space"); tap("space")
        waitFor("automatic shift after double-space period", 5000) { TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, "T") } != null }
        tap("T"); type("here")
        var typed = ""
        onHost { typed = it.second.text.toString() }
        assertEquals("Hi. There", typed)
    }
}
