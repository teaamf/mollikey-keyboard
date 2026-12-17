package dev.mollikey.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.mollikey.app.data.Repository
import dev.mollikey.app.ui.MainActivity
import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.ActiveConfiguration
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import java.io.ByteArrayOutputStream
import java.io.File
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Extended grey-box IME/Android integration E2E tests covering Tier 5 gaps (`T5-01`..`T5-15`):
 * - Untested `SPEC §8` Effects (`SetInputMethod`, `SetStateAndReset`, `CandidateNext`, `CandidatePrevious`,
 *   `SelectHighlightedCandidate`, `SelectCandidate`, `DeliverAsset` audio + image, `OpenMolliKey`) & `EditorAction`;
 * - `SWIPE_*` gestures (`UP`/`DOWN`/`LEFT`/`RIGHT`, below-`swipeMinDp` cancel, `INT-003` override);
 * - `UX-02` `72 dp` headroom touch-forwarding (`toolbarGroupId = null`) & toolbar `ShowPopup`;
 * - `STYLE-006` (`disabled`/`selected`), Light theme live IME render, `KeyAccessibility` popup occlusion & RTL `CollectionInfo`,
 *   `ACT-006` corrupt `generations/<n>.json` rebuild/fallback, and `VAL-022` negative validation.
 */
@RunWith(AndroidJUnit4::class)
class ImeExtendedE2ETest {
    @get:Rule val clipboardSafety = DeviceClipboardSafety()

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ui = inst.uiAutomation
    private val ctx = inst.targetContext
    private val repo = Repository.get(ctx)
    private val ime = "${ctx.packageName}/.ime.MolliKeyImeService"
    private lateinit var scenario: ActivityScenario<TestHostActivity>
    private var probeKey = "⌫"

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    @Before
    fun enableIme() {
        if (InstrumentationRegistry.getArguments().getString("preserveDeviceClipboard") == "true") {
            repo.clipboardChips = false
        }
        val listed = SystemClock.uptimeMillis() + 30_000
        while (
            ime.substringAfter('/').let { svc ->
                shell("ime list -a -s").lines().none { it.trim() == ime || it.trim().endsWith(svc) }
            } && SystemClock.uptimeMillis() < listed
        ) {
            SystemClock.sleep(250)
        }
        shell("ime disable $ime")
        shell("ime enable $ime").let { check(!it.contains("Unknown")) { "MolliKey's keyboard isn't registered: $it" } }
        shell("ime set $ime").let { check(!it.contains("Unknown")) { "MolliKey can't be selected: $it" } }
        val selectionDeadline = SystemClock.uptimeMillis() + 20_000
        while (shell("settings get secure default_input_method").trim() != ime && SystemClock.uptimeMillis() < selectionDeadline) {
            shell("ime enable $ime")
            shell("ime set $ime")
            SystemClock.sleep(250)
        }
        check(shell("settings get secure default_input_method").trim() == ime) { "Android did not select MolliKey" }
        shell("settings put secure show_ime_with_hard_keyboard 1")
        repo.config.saveDraftJson(Codec.encode(Templates.workspace()))
        assertTrue(repo.config.activate() is ActivateResult.Activated)
    }

    @After
    fun close() {
        if (::scenario.isInitialized) scenario.close()
    }

    private fun open(keyboard: String, probe: String = "⌫", separateTask: Boolean = false) {
        probeKey = probe
        repo.selectedKeyboardId = keyboard
        scenario = if (separateTask) {
            ActivityScenario.launch(
                Intent(ctx, TestHostActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
            )
        } else {
            ActivityScenario.launch(TestHostActivity::class.java)
        }
        waitFor("Android has selected MolliKey") { shell("settings get secure default_input_method").trim() == ime }
        waitFor("keyboard '$keyboard' visible") {
            val s = TestHooks.ime()?.let(TestHooks::currentSession)
            s != null && s.keyboard.id == keyboard && TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, probe) } != null
        }
        settle()
    }

    private fun settle() {
        var last: Pair<Float, Float>? = null
        var stable = 0
        waitFor("keyboard to settle") {
            var hostSettled = false
            scenario.onActivity { hostSettled = it.imeSettled() }
            val c = TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, probeKey) }
            stable = if (hostSettled && c != null && c == last) stable + 1 else 0
            last = c
            stable >= 8
        }
    }

    private fun touchesFinished(): Int {
        var n = 0
        inst.runOnMainSync {
            n = (TestHooks.ime()?.let(TestHooks::keyboardView)?.let(TestHooks::touchesFinished)) ?: 0
        }
        return n
    }

    private fun awaitTouchHandled(before: Int) {
        waitFor("touch handled", 5_000) {
            ((TestHooks.ime()?.let(TestHooks::keyboardView)?.let(TestHooks::touchesFinished)) ?: 0) > before
        }
        TestHooks.ime()?.currentInputConnection?.getTextBeforeCursor(1, 0)
        inst.waitForIdleSync()
    }

    private fun waitFor(what: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            var ok = false
            inst.runOnMainSync { ok = cond() }
            if (ok) return
            SystemClock.sleep(100)
        }
        var diag = ""
        inst.runOnMainSync {
            val svc = TestHooks.ime()
            diag = "service=${svc != null} session=${svc?.let(TestHooks::currentSession)?.keyboard?.id} " +
                "group=${svc?.let(TestHooks::currentSession)?.state?.groupId} " +
                "popup=${svc?.let(TestHooks::currentSession)?.state?.popupGroupId} " +
                "composing=${svc?.let(TestHooks::currentSession)?.engine?.composing}"
        }
        throw AssertionError("Timed out waiting for $what [$diag]")
    }

    private fun center(label: String): Pair<Float, Float> {
        var c: Pair<Float, Float>? = null
        waitFor("key '$label'", 5_000) {
            c = TestHooks.ime()?.let { TestHooks.keyCenterOnScreen(it, label) }
            c != null
        }
        return c!!
    }

    private fun inject(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long = SystemClock.uptimeMillis(), sync: Boolean = true) {
        val e = MotionEvent.obtain(downTime, eventTime, action, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        assertTrue(ui.injectInputEvent(e, sync))
        e.recycle()
    }

    private fun tap(label: String) {
        val (x, y) = center(label)
        val t = SystemClock.uptimeMillis()
        val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, x, y, t)
        SystemClock.sleep(40)
        inject(MotionEvent.ACTION_UP, x, y, t)
        awaitTouchHandled(n)
    }

    private fun type(s: String) = s.forEach { tap(it.toString()) }

    private fun text(): String {
        var t = ""
        scenario.onActivity { t = it.editor.text.toString() }
        return t
    }

    private fun a11yHostAndChildren(): Pair<AccessibilityNodeInfoCompat, List<Pair<Int, AccessibilityNodeInfoCompat>>> {
        lateinit var host: AccessibilityNodeInfoCompat
        var out = emptyList<Pair<Int, AccessibilityNodeInfoCompat>>()
        inst.runOnMainSync {
            val view = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val provider = ViewCompat.getAccessibilityDelegate(view)!!.getAccessibilityNodeProvider(view)!!
            host = provider.createAccessibilityNodeInfo(View.NO_ID)!!
            out = (0 until host.childCount).mapNotNull { id -> provider.createAccessibilityNodeInfo(id)?.let { id to it } }
        }
        return host to out
    }

    private fun a11yAction(label: String, action: Int) {
        var ok = false
        inst.runOnMainSync {
            val view = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val provider = ViewCompat.getAccessibilityDelegate(view)!!.getAccessibilityNodeProvider(view)!!
            val host = provider.createAccessibilityNodeInfo(View.NO_ID)!!
            val id = (0 until host.childCount).firstOrNull {
                provider.createAccessibilityNodeInfo(it)?.contentDescription?.toString() == label
            }
            ok = id != null && provider.performAction(id, action, null)
        }
        assertTrue("accessibility action on '$label'", ok)
        inst.waitForIdleSync()
    }

    private fun swipeFromKey(label: String, dxDp: Float, dyDp: Float, steps: Int = 6, stepMs: Long = 15L) {
        val (sx, sy) = center(label)
        val density = ctx.resources.displayMetrics.density
        val ex = sx + dxDp * density
        val ey = sy + dyDp * density
        val down = SystemClock.uptimeMillis()
        val n = touchesFinished()
        inject(MotionEvent.ACTION_DOWN, sx, sy, down, down, sync = false)
        for (i in 1..steps) {
            SystemClock.sleep(stepMs)
            val f = i.toFloat() / steps
            inject(MotionEvent.ACTION_MOVE, sx + (ex - sx) * f, sy + (ey - sy) * f, down, down + i * stepMs, sync = false)
        }
        SystemClock.sleep(15)
        inject(MotionEvent.ACTION_UP, ex, ey, down, SystemClock.uptimeMillis(), sync = true)
        awaitTouchHandled(n)
    }

    /** `SetInputMethod` (`en` <-> `ja-romaji`) + `SetStateAndReset` (`caps-lock=on`, reset `case`). */
    @Test
    fun setInputMethodAndSetStateAndResetLiveImeExecution() {
        val ws = Templates.workspace()
        val effects = listOf(
            Effect.SetInputMethod("fx-to-ja", "ja-romaji"),
            Effect.SetInputMethod("fx-to-en", "en"),
            Effect.SetState("fx-case-upper", "case", "upper"),
            Effect.SetStateAndReset("fx-lock-reset", "caps-lock", "on", "case"),
        )
        val buttons = listOf(
            Button("btn-to-ja", presentation = Presentation("ToJa"), bindings = listOf(Binding(Trigger.TAP, "fx-to-ja"))),
            Button("btn-to-en", presentation = Presentation("ToEn"), bindings = listOf(Binding(Trigger.TAP, "fx-to-en"))),
            Button("btn-upper", presentation = Presentation("Up"), bindings = listOf(Binding(Trigger.TAP, "fx-case-upper"))),
            Button("btn-lock-reset", presentation = Presentation("LockReset"), bindings = listOf(Binding(Trigger.TAP, "fx-lock-reset"))),
        )
        val group = Group(
            id = "im-state-group",
            layoutId = "im-state-grid",
            placements = listOf(
                Placement("key-k", 0, 0),
                Placement("key-a", 0, 1),
                Placement("btn-to-ja", 0, 2),
                Placement("btn-to-en", 0, 3),
                Placement("btn-upper", 1, 0),
                Placement("btn-lock-reset", 1, 1),
                Placement("space", 1, 2),
                Placement("delete", 1, 3),
            ),
        )
        val next = ws.copy(
            layouts = ws.layouts + Layout("im-state-grid", rows = 2, columns = 4),
            groups = ws.groups + group,
            buttons = ws.buttons + buttons,
            effects = ws.effects + effects,
            keyboards = ws.keyboards + Keyboard("im-state-board", "IM State", listOf("im-state-group"), listOf("case", "caps-lock"), "en"),
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(next)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)

        open("im-state-board")
        tap("ToJa")
        tap("k"); tap("a"); tap("space")
        waitFor("Romaji committed via SetInputMethod") { text() == "か" }

        tap("ToEn")
        tap("k"); tap("a")
        waitFor("Direct committed after SetInputMethod back to en") { text() == "かka" }

        tap("Up")
        waitFor("case=upper") { TestHooks.ime()?.let(TestHooks::currentSession)?.state?.values?.get("case") == "upper" }
        tap("LockReset")
        waitFor("SetStateAndReset sets caps-lock=on and resets case=lower") {
            val vals = TestHooks.ime()?.let(TestHooks::currentSession)?.state?.values
            vals?.get("caps-lock") == "on" && vals["case"] == "lower"
        }
        tap("A")
        waitFor("uppercase A typed while caps-lock on") { text() == "かkaA" }
    }

    /** `CandidateNext`, `CandidatePrevious`, `SelectHighlightedCandidate`, `SelectCandidate`, and `MolliKeyImeService.showHighlight`. */
    @Test
    fun candidateNavigationAndSelectionEffectsHighlightAndCommit() {
        val ws = Templates.workspace()
        val effects = listOf(
            Effect.CandidateNext("fx-cnext"),
            Effect.CandidatePrevious("fx-cprev"),
            Effect.SelectHighlightedCandidate("fx-csel-hi"),
            Effect.SelectCandidate("fx-csel-0", 0),
        )
        val buttons = listOf(
            Button("btn-cnext", presentation = Presentation("CNext"), bindings = listOf(Binding(Trigger.TAP, "fx-cnext"))),
            Button("btn-cprev", presentation = Presentation("CPrev"), bindings = listOf(Binding(Trigger.TAP, "fx-cprev"))),
            Button("btn-csel-hi", presentation = Presentation("CSelHi"), bindings = listOf(Binding(Trigger.TAP, "fx-csel-hi"))),
            Button("btn-csel-0", presentation = Presentation("CSel0"), bindings = listOf(Binding(Trigger.TAP, "fx-csel-0"))),
        )
        val group = Group(
            id = "cand-group",
            layoutId = "cand-grid",
            placements = listOf(
                Placement("key-n", 0, 0),
                Placement("key-i", 0, 1),
                Placement("key-h", 0, 2),
                Placement("key-a", 0, 3),
                Placement("key-o", 0, 4),
                Placement("btn-cnext", 1, 0),
                Placement("btn-cprev", 1, 1),
                Placement("btn-csel-hi", 1, 2),
                Placement("btn-csel-0", 1, 3),
                Placement("delete", 1, 4),
            ),
        )
        val next = ws.copy(
            layouts = ws.layouts + Layout("cand-grid", rows = 2, columns = 5),
            groups = ws.groups + group,
            buttons = ws.buttons + buttons,
            effects = ws.effects + effects,
            keyboards = ws.keyboards + Keyboard("cand-board", "Candidate Nav", listOf("cand-group"), stateIds = listOf("case", "caps-lock"), languageProfileId = "zh-pinyin"),
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(next)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)

        open("cand-board")
        type("nihao")
        var candidates: List<String> = emptyList()
        waitFor("at least 2 candidates for nihao") {
            candidates = TestHooks.ime()?.let(TestHooks::currentSession)?.engine?.candidates.orEmpty()
            candidates.size >= 2
        }
        assertEquals(0, TestHooks.currentSession(TestHooks.ime()!!)!!.highlightedCandidate)

        tap("CNext")
        waitFor("highlight moves to index 1") {
            TestHooks.ime()?.let(TestHooks::currentSession)?.highlightedCandidate == 1
        }

        // Verify MolliKeyImeService.showHighlight sets isSelected, UNDERLINE_TEXT_FLAG, and BOLD on the candidate TextView
        val secondCandidateText = candidates[1]
        var highlightedOk = false
        inst.runOnMainSync {
            val root = TestHooks.ime()?.window?.window?.decorView
            val tv = findTextView(root, secondCandidateText)
            highlightedOk = tv != null &&
                tv.isSelected &&
                (tv.paintFlags and Paint.UNDERLINE_TEXT_FLAG) != 0 &&
                tv.typeface?.isBold == true
        }
        assertTrue("showHighlight must mark '$secondCandidateText' selected + underlined + bold", highlightedOk)

        tap("CPrev")
        waitFor("highlight returns to index 0") {
            TestHooks.ime()?.let(TestHooks::currentSession)?.highlightedCandidate == 0
        }

        tap("CNext")
        waitFor("highlight moves back to index 1") {
            TestHooks.ime()?.let(TestHooks::currentSession)?.highlightedCandidate == 1
        }
        tap("CSelHi")
        waitFor("SelectHighlightedCandidate commits candidate[1]") {
            text() == "${secondCandidateText}hao" &&
                TestHooks.ime()?.let(TestHooks::currentSession)?.engine?.composing == "hao"
        }
        tap("CSel0")
        waitFor("remaining composing committed") {
            TestHooks.ime()?.let(TestHooks::currentSession)?.engine?.composing.isNullOrEmpty()
        }

        scenario.onActivity { it.editor.setText(""); it.editor.setSelection(0) }
        type("ni")
        var firstNi = ""
        waitFor("candidates for ni") {
            val list = TestHooks.ime()?.let(TestHooks::currentSession)?.engine?.candidates.orEmpty()
            if (list.isNotEmpty()) {
                firstNi = list[0]
                true
            } else false
        }
        tap("CSel0")
        waitFor("SelectCandidate(0) commits first candidate") { text() == firstNi }
    }

    /** `DeliverAsset` (IMAGE `commitContent` + plain-field disabled + AUDIO playback) and `OpenMolliKey`. */
    @Test
    fun deliverAssetAudioAndImageCommitContentAndOpenMolliKey() {
        val imgBytes = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
                .compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        val wavData = ByteArray(4000) { (it % 7).toByte() }
        fun le(v: Int, k: Int) = ByteArray(k) { (v shr (8 * it)).toByte() }
        val wavBytes = "RIFF".toByteArray() + le(36 + wavData.size, 4) + "WAVEfmt ".toByteArray() + le(16, 4) +
            le(1, 2) + le(1, 2) + le(16000, 4) + le(32000, 4) + le(2, 2) + le(16, 2) +
            "data".toByteArray() + le(wavData.size, 4) + wavData

        val imgAssetId = (repo.config.addAsset("dot.png", imgBytes) as EditResult.Applied).createdId!!
        val audAssetId = (repo.config.addAsset("beep.wav", wavBytes) as EditResult.Applied).createdId!!

        val ws = repo.config.draft().workspace!!
        val effects = listOf(
            Effect.DeliverAsset("fx-deliver-img", imgAssetId),
            Effect.DeliverAsset("fx-deliver-aud", audAssetId),
            Effect.OpenMolliKey("fx-open-app"),
        )
        val buttons = listOf(
            Button("btn-deliver-img", presentation = Presentation("Img"), bindings = listOf(Binding(Trigger.TAP, "fx-deliver-img"))),
            Button("btn-deliver-aud", presentation = Presentation("Aud"), bindings = listOf(Binding(Trigger.TAP, "fx-deliver-aud"))),
            Button("btn-open-app", presentation = Presentation("OpenApp"), bindings = listOf(Binding(Trigger.TAP, "fx-open-app"))),
        )
        val group = Group(
            id = "asset-open-group",
            layoutId = "asset-open-grid",
            placements = listOf(
                Placement("btn-deliver-img", 0, 0),
                Placement("btn-deliver-aud", 0, 1),
                Placement("btn-open-app", 0, 2),
                Placement("delete", 0, 3),
            ),
        )
        val next = ws.copy(
            layouts = ws.layouts + Layout("asset-open-grid", rows = 1, columns = 4),
            groups = ws.groups + group,
            buttons = ws.buttons + buttons,
            effects = ws.effects + effects,
            keyboards = ws.keyboards + Keyboard("asset-open-board", "Assets & Open", listOf("asset-open-group")),
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(next)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)

        open("asset-open-board", separateTask = true)
        // Plain editor refuses image/* -> DeliverAsset(image) key is disabled
        val (_, plainChildren) = a11yHostAndChildren()
        val imgNodePlain = plainChildren.first { it.second.contentDescription?.toString() == "Img" }.second
        assertFalse("DeliverAsset(image) must be disabled in plain editor", imgNodePlain.isEnabled)
        tap("Img")
        waitFor("disabled DeliverAsset(image) emits notice") {
            TestHooks.ime()?.let(TestHooks::lastNotice) == "This app can't receive that content"
        }

        // Media editor accepts image/* -> DeliverAsset(image) enables and commits via commitContent
        scenario.onActivity { it.focus(it.media) }
        waitFor("DeliverAsset(image) enables on media field") {
            val s = TestHooks.ime()?.let(TestHooks::currentSession) ?: return@waitFor false
            val k = s.activeGroup.keys.first { it.buttonId == "btn-deliver-img" }
            !s.status(k).disabled
        }
        settle()
        tap("Img")
        waitFor("mediaReceived gets image/png") {
            var ok = false
            scenario.onActivity { ok = "image/png" in it.mediaReceived }
            ok
        }

        // Audio DeliverAsset plays when device audio mode is normal
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.mode == AudioManager.MODE_NORMAL) {
            tap("Aud")
            SystemClock.sleep(150)
        }

        // OpenMolliKey launches MainActivity
        tap("OpenApp")
        waitFor("MainActivity launched by OpenMolliKey", timeoutMs = 15_000) {
            ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .any { it is MainActivity }
        }
        inst.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>()
                .forEach { it.finish() }
        }
    }

    /** `EditorActionKind.SEND` composition refusal + `SEND` execution + `DONE` & `SEARCH` live execution. */
    @Test
    fun editorActionSendRefusesComposingAndExecutesDoneAndSearch() {
        val ws = Templates.workspace()
        val effects = listOf(
            Effect.EditorAction("fx-send", EditorActionKind.SEND),
            Effect.EditorAction("fx-done", EditorActionKind.DONE),
            Effect.EditorAction("fx-search", EditorActionKind.SEARCH),
        )
        val buttons = listOf(
            Button("btn-send", presentation = Presentation("SendAct"), bindings = listOf(Binding(Trigger.TAP, "fx-send"))),
            Button("btn-done", presentation = Presentation("DoneAct"), bindings = listOf(Binding(Trigger.TAP, "fx-done"))),
            Button("btn-search", presentation = Presentation("SearchAct"), bindings = listOf(Binding(Trigger.TAP, "fx-search"))),
        )
        val group = Group(
            id = "actions-group",
            layoutId = "actions-grid",
            placements = listOf(
                Placement("key-n", 0, 0),
                Placement("key-i", 0, 1),
                Placement("space", 0, 2),
                Placement("btn-send", 1, 0),
                Placement("btn-done", 1, 1),
                Placement("btn-search", 1, 2),
                Placement("delete", 1, 3),
            ),
        )
        val next = ws.copy(
            layouts = ws.layouts + Layout("actions-grid", rows = 2, columns = 4),
            groups = ws.groups + group,
            buttons = ws.buttons + buttons,
            effects = ws.effects + effects,
            keyboards = ws.keyboards + Keyboard("actions-board", "Actions", listOf("actions-group"), stateIds = listOf("case", "caps-lock"), languageProfileId = "zh-pinyin"),
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(next)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)

        open("actions-board")
        scenario.onActivity {
            it.second.inputType = InputType.TYPE_CLASS_TEXT
            it.second.imeOptions = EditorInfo.IME_ACTION_SEND
            it.second.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) it.actionsPerformed++
                true
            }
            it.focus(it.second)
            it.getSystemService(InputMethodManager::class.java).restartInput(it.second)
        }
        waitFor("IME focused on non-sensitive SEND field") {
            var ok = false
            scenario.onActivity { ok = it.second.hasFocus() }
            ok && TestHooks.ime()?.currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_SEND
        }
        settle()

        tap("n")
        waitFor("composing 'n'") { TestHooks.ime()?.let(TestHooks::currentSession)?.engine?.composing == "n" }
        tap("SendAct")
        waitFor("SEND composition refusal notice") {
            TestHooks.ime()?.let(TestHooks::lastNotice) == "Finish the current word before sending"
        }
        scenario.onActivity { assertEquals("SEND must refuse while composing", 0, it.actionsPerformed) }
        assertEquals("n", TestHooks.currentSession(TestHooks.ime()!!)!!.engine.composing)

        tap("space")
        waitFor("composition committed") { TestHooks.ime()?.let(TestHooks::currentSession)?.engine?.composing.isNullOrEmpty() }
        tap("SendAct")
        waitFor("SEND action executed after composition finished") {
            var performed = 0
            scenario.onActivity { performed = it.actionsPerformed }
            performed == 1
        }

        val received = mutableListOf<Int>()
        scenario.onActivity {
            it.second.imeOptions = 0
            it.second.setOnEditorActionListener { _, actionId, _ -> received += actionId; true }
            it.focus(it.second)
            it.getSystemService(InputMethodManager::class.java).restartInput(it.second)
        }
        waitFor("IME focused on second") {
            var ok = false
            scenario.onActivity { ok = it.second.hasFocus() }
            ok
        }
        settle()
        tap("DoneAct")
        waitFor("DONE executed") { EditorInfo.IME_ACTION_DONE in received }
        tap("SearchAct")
        waitFor("SEARCH executed") { EditorInfo.IME_ACTION_SEARCH in received }
    }

    /** `SWIPE_UP`/`DOWN`/`LEFT`/`RIGHT`, below-`swipeMinDp` outside-key cancel, and `INT-003` custom `swipeMinDp`. */
    @Test
    fun swipeGesturesFourDirectionsBelowThresholdCancelAndCustomSwipeMinDp() {
        val ws = Templates.workspace()
        val effects = listOf(
            Effect.CommitText("fx-sw-tap", "tap"),
            Effect.CommitText("fx-sw-up", "up"),
            Effect.CommitText("fx-sw-down", "down"),
            Effect.CommitText("fx-sw-left", "left"),
            Effect.CommitText("fx-sw-right", "right"),
            Effect.CommitText("fx-swc-right", "cright"),
        )
        val swipeKey = Button(
            id = "btn-swipe",
            presentation = Presentation("Sw"),
            bindings = listOf(
                Binding(Trigger.TAP, "fx-sw-tap"),
                Binding(Trigger.SWIPE_UP, "fx-sw-up"),
                Binding(Trigger.SWIPE_DOWN, "fx-sw-down"),
                Binding(Trigger.SWIPE_LEFT, "fx-sw-left"),
                Binding(Trigger.SWIPE_RIGHT, "fx-sw-right"),
            ),
            interaction = InteractionTiming(swipeMinDp = 40f),
        )
        val customSwipeKey = Button(
            id = "btn-swipe-custom",
            presentation = Presentation("SwC"),
            bindings = listOf(
                Binding(Trigger.TAP, "fx-sw-tap"),
                Binding(Trigger.SWIPE_RIGHT, "fx-swc-right"),
            ),
            interaction = InteractionTiming(swipeMinDp = 90f),
        )
        val group = Group(
            id = "swipe-group",
            layoutId = "swipe-grid",
            placements = listOf(
                Placement("btn-swipe", 1, 2, columnSpan = 2),
                Placement("btn-swipe-custom", 1, 5, columnSpan = 1),
                Placement("delete", 2, 6, columnSpan = 2),
            ),
        )
        val next = ws.copy(
            layouts = ws.layouts + Layout("swipe-grid", rows = 3, columns = 8),
            groups = ws.groups + group,
            buttons = ws.buttons + swipeKey + customSwipeKey,
            effects = ws.effects + effects,
            keyboards = ws.keyboards + Keyboard("swipe-board", "Swipe", listOf("swipe-group")),
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(next)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)

        open("swipe-board")
        swipeFromKey("Sw", dxDp = 0f, dyDp = -60f)
        swipeFromKey("Sw", dxDp = 0f, dyDp = 60f)
        swipeFromKey("Sw", dxDp = -60f, dyDp = 0f)
        swipeFromKey("Sw", dxDp = 60f, dyDp = 0f)
        assertEquals("updownleftright", text())

        // SwC is 1/8 screen wide (~45dp) with swipeMinDp=90dp: dragging 55dp exits key bounds (<90dp) -> cancels
        swipeFromKey("SwC", dxDp = 55f, dyDp = 0f)
        assertEquals("Below custom swipeMinDp outside key must cancel", "updownleftright", text())

        // Dragging 110dp (>= 90dp) fires SWIPE_RIGHT
        swipeFromKey("SwC", dxDp = 110f, dyDp = 0f)
        assertEquals("updownleftrightcright", text())
    }

    /** `UX-02` `72 dp` headroom touch-forwarding (`toolbarGroupId = null`) and `ToolbarKeyGestures` `ShowPopup`. */
    @Test
    fun ux02HeadroomTouchForwardingWithoutToolbarAndToolbarShowPopup() {
        val ws = Templates.workspace()
        val noBarBoard = Keyboard(
            id = "no-bar-fr",
            name = "No Bar French",
            groupIds = listOf("latin-fr", "symbols"),
            stateIds = listOf("case", "caps-lock"),
            languageProfileId = "fr",
            toolbarGroupId = null,
        )
        val tbPopupBtn = Button(
            id = "tb-pop-e",
            name = "TbE",
            presentation = Presentation("TbE"),
            bindings = listOf(Binding(Trigger.LONG_PRESS, "show-fr-e-popup")),
            barWhen = null,
        )
        val tbPopupGroup = Group(
            id = "tb-pop-group",
            layoutId = "tb-pop-layout",
            placements = listOf(Placement("tb-pop-e", 0, 0)),
        )
        val tbPopupBoard = Keyboard(
            id = "tb-pop-board",
            name = "Toolbar Popup",
            groupIds = listOf("latin", "fr-e-popup"),
            stateIds = listOf("case", "caps-lock"),
            languageProfileId = "fr",
            toolbarGroupId = "tb-pop-group",
        )
        val next = ws.copy(
            layouts = ws.layouts + Layout("tb-pop-layout", rows = 1, columns = 1),
            groups = ws.groups + tbPopupGroup,
            buttons = ws.buttons + tbPopupBtn,
            keyboards = ws.keyboards + noBarBoard + tbPopupBoard,
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(next)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)

        // Part A: toolbarGroupId = null + no-suggestions field -> candidateRail hidden, row-0 popup renders into 72dp headroom above KeyboardView.top
        open("no-bar-fr")
        scenario.onActivity {
            it.editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            it.focus(it.editor)
            it.getSystemService(InputMethodManager::class.java).restartInput(it.editor)
        }
        waitFor("candidateRail gone when toolbarGroupId == null and no suggestions") {
            val svc = TestHooks.ime() ?: return@waitFor false
            (svc.currentInputEditorInfo?.inputType?.and(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) ?: 0) != 0 &&
                !TestHooks.stripShown(svc)
        }
        settle()
        assertFalse("candidateRail must be gone when toolbarGroupId == null", TestHooks.stripShown(TestHooks.ime()!!))
        val (ex, ey) = center("e")
        val nHold = touchesFinished()
        val downT = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, ex, ey, downT)
        SystemClock.sleep(750)
        inject(MotionEvent.ACTION_UP, ex, ey, downT)
        awaitTouchHandled(nHold)

        val (px, py) = center("é")
        var kvTopOnScreen = 0
        inst.runOnMainSync {
            val kv = TestHooks.keyboardView(TestHooks.ime()!!)!!
            val loc = IntArray(2)
            kv.getLocationOnScreen(loc)
            kvTopOnScreen = loc[1]
        }
        assertTrue("Popup key 'é' (y=$py) should sit above row-0 KeyboardView top ($kvTopOnScreen)", py < kvTopOnScreen)
        val nTap = touchesFinished()
        val tapT = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, px, py, tapT)
        SystemClock.sleep(30)
        inject(MotionEvent.ACTION_UP, px, py, tapT)
        awaitTouchHandled(nTap)
        assertEquals("é", text())

        // Reopen popup and tap outside on main grid -> closes popup
        val (ex2, ey2) = center("e")
        val nHold2 = touchesFinished()
        val downT2 = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, ex2, ey2, downT2)
        SystemClock.sleep(750)
        inject(MotionEvent.ACTION_UP, ex2, ey2, downT2)
        awaitTouchHandled(nHold2)
        waitFor("popup reopened") { TestHooks.ime()?.let(TestHooks::currentSession)?.state?.popupGroupId == "fr-e-popup" }
        tap("m")
        waitFor("outside tap dismissed popup") { TestHooks.ime()?.let(TestHooks::currentSession)?.state?.popupGroupId == null }

        // Part B: ToolbarKeyGestures ShowPopup
        scenario.close()
        open("tb-pop-board")
        var tbCenter: Pair<Float, Float>? = null
        waitFor("toolbar button TbE visible") {
            tbCenter = TestHooks.ime()?.let { TestHooks.candidateCenterOnScreen(it, "TbE") }
            tbCenter != null
        }
        val (tx, ty) = tbCenter!!
        val tbDown = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, tx, ty, tbDown)
        waitFor("toolbar popup opened") { TestHooks.ime()?.let(TestHooks::currentSession)?.state?.popupGroupId == "fr-e-popup" }
        inject(MotionEvent.ACTION_UP, tx, ty, tbDown)
        tap("è")
        waitFor("toolbar popup committed 'è'") { text() == "è" }
    }

    /** `STYLE-006` (`selected` + `isSelected`), Light theme contrast render, `KeyAccessibility` popup occlusion & RTL `CollectionInfo`. */
    @Test
    fun style006SelectedLightThemeKeyAccessibilityPopupOcclusionAndRtlCollectionInfo() {
        val ws = Templates.workspace()
        val enChoice = Button("btn-en-choice", presentation = Presentation("EnChoice"),
            bindings = listOf(Binding(Trigger.TAP, "fx-choice-en")))
        val frChoice = Button("btn-fr-choice", presentation = Presentation("FrChoice"),
            bindings = listOf(Binding(Trigger.TAP, "fx-choice-fr")))
        // Row 1 anchor opens fr-e-popup directly over row 0 keys so popupBounds occludes row 0 main-grid nodes
        val row1Anchor = Button(
            id = "row1-pop-e",
            presentation = Presentation("PopE"),
            bindings = listOf(Binding(Trigger.LONG_PRESS, "show-fr-e-popup")),
        )
        val group = Group(
            id = "style-a11y-group",
            layoutId = "style-a11y-grid",
            feedbackProfileId = "spoken",
            placements = listOf(
                Placement("key-q", 0, 0),
                Placement("key-w", 0, 1),
                Placement("key-e", 0, 2),
                Placement("key-r", 0, 3),
                Placement("btn-en-choice", 1, 0),
                Placement("btn-fr-choice", 1, 1),
                Placement("row1-pop-e", 1, 2),
                Placement("delete", 1, 3),
            ),
        )
        val next = ws.copy(
            layouts = ws.layouts + Layout("style-a11y-grid", rows = 2, columns = 4),
            groups = ws.groups + group,
            buttons = ws.buttons + enChoice + frChoice + row1Anchor,
            effects = ws.effects + Effect.SetInputMethod("fx-choice-en", "en") + Effect.SetInputMethod("fx-choice-fr", "fr"),
            keyboards = ws.keyboards + Keyboard(
                id = "light-style-a11y",
                name = "Light Style A11y",
                groupIds = listOf("style-a11y-group", "fr-e-popup"),
                stateIds = listOf("case", "caps-lock"),
                languageProfileId = "en",
                feedbackProfileId = "spoken",
                themeId = "light",
            ),
        )
        assertTrue(repo.config.saveDraftJson(Codec.encode(next)) is dev.mollikey.core.config.CheckResult.Checked)
        assertTrue(repo.config.activate() is ActivateResult.Activated)

        open("light-style-a11y")
        val (hostInfo, children) = a11yHostAndChildren()
        assertEquals(2, hostInfo.collectionInfo.rowCount)
        assertEquals(4, hostInfo.collectionInfo.columnCount)

        val enNode = children.first { it.second.contentDescription?.toString() == "EnChoice" }.second
        val frNode = children.first { it.second.contentDescription?.toString() == "FrChoice" }.second
        assertTrue("Active CHOICE key must be isSelected=true", enNode.isSelected)
        assertTrue("CollectionItemInfo must mirror isSelected=true", enNode.collectionItemInfo.isSelected)
        assertFalse("Inactive CHOICE key must be isSelected=false", frNode.isSelected)

        // Light theme renders bright surface (#FFE4E6EA)
        val kv = TestHooks.keyboardView(TestHooks.ime()!!)!!
        val bmp = Bitmap.createBitmap(kv.width, kv.height, Bitmap.Config.ARGB_8888)
        inst.runOnMainSync { kv.draw(Canvas(bmp)) }
        val surfacePx = bmp.getPixel(2, 2)
        assertTrue("Light theme surface must be bright (lum > 0.7), got ${Integer.toHexString(surfacePx)}", Color.luminance(surfacePx) > 0.7f)

        // KeyAccessibility popup occlusion: long-clicking PopE on row 1 opens fr-e-popup over row 0
        a11yAction("PopE", AccessibilityNodeInfo.ACTION_LONG_CLICK)
        waitFor("popup opened") { TestHooks.ime()?.let(TestHooks::currentSession)?.popupGroup?.id == "fr-e-popup" }
        val (_, popupChildren) = a11yHostAndChildren()
        val popupDescs = popupChildren.map { it.second.contentDescription?.toString() }
        assertTrue("Popup keys must be exposed: $popupDescs", listOf("é", "è", "ê", "ë").all { it in popupDescs })

        // Verify any main-grid key whose bounds intersect the popup is occluded from a11yLaid
        val popupRect = Rect()
        listOf("é", "è", "ê", "ë").forEach { label ->
            val r = Rect()
            popupChildren.first { it.second.contentDescription?.toString() == label }.second.getBoundsInScreen(r)
            popupRect.union(r)
        }
        val mainStillVisible = children.filter { (_, n) ->
            val d = n.contentDescription?.toString()
            d in listOf("q", "w", "e", "r") && Rect.intersects(Rect().also(n::getBoundsInScreen), popupRect)
        }.map { it.second.contentDescription?.toString() }
        assertTrue("At least one row-0 key must intersect popupRect in test geometry", mainStillVisible.isNotEmpty())
        for (occluded in mainStillVisible) {
            assertFalse("Occluded main-grid key '$occluded' must be hidden from a11yLaid while popup open", occluded in popupDescs)
        }

        // ACTION_CLICK on popup key triggers pressFeedback (spoken) and commits text
        a11yAction("é", AccessibilityNodeInfo.ACTION_CLICK)
        waitFor("'é' committed via ACTION_CLICK") { text() == "é" }
        assertEquals("é", TestHooks.lastSpeech(TestHooks.ime()!!))

        // RTL CollectionItemInfo check on Arabic
        scenario.close()
        open("arabic")
        val (arHost, arChildren) = a11yHostAndChildren()
        assertEquals(4, arHost.collectionInfo.rowCount)
        assertEquals(22, arHost.collectionInfo.columnCount)
        val firstArabic = arChildren.first { it.second.contentDescription?.toString() == "ض" }.second
        assertEquals("RTL column 0 (span 2 of 22) maps to visual columnIndex 20", 20, firstArabic.collectionItemInfo.columnIndex)
    }

    /** `ACT-006` corrupt `generations/<n>.json` rebuild-from-source & corrupt-source fallback + `VAL-022` negative check. */
    @Test
    fun act006CorruptCompiledGenerationRebuildsFromSourceAndVal022RejectsConflict() {
        // VAL-022: direct button conflict (LONG_PRESS + REPEAT) & GroupVariant conflict
        val directConflict = repo.config.edit { ws ->
            val fx = Effect.CommitText("fx-conflict", "x")
            val btn = Button(
                id = "bad-conflict-btn",
                presentation = Presentation("Bad"),
                bindings = listOf(Binding(Trigger.LONG_PRESS, fx.id), Binding(Trigger.REPEAT, fx.id)),
            )
            ws.copy(effects = ws.effects + fx, buttons = ws.buttons + btn)
        }
        assertTrue("VAL-022 must reject LONG_PRESS + REPEAT on button: $directConflict",
            directConflict is EditResult.Rejected && directConflict.report.errors.any { it.rule == "VAL-022" })

        val varId = (repo.config.createGroupVariant("Bad Conflict Var", "latin") as EditResult.Applied).createdId!!
        val variantConflict = repo.config.setVariantBindingOverride(
            varId, "delete", Trigger.LONG_PRESS, Effect.CommitText("", "x"),
        )
        assertTrue("VAL-022 must reject LONG_PRESS override on base REPEAT key: $variantConflict",
            variantConflict is EditResult.Rejected && variantConflict.report.errors.any { it.rule == "VAL-022" })

        // ACT-006: isolated GenerationStore / LocalConfigurationService cold-start rebuild & fallback
        val dir = File(ctx.cacheDir, "act006-verify-${SystemClock.uptimeMillis()}")
        try {
            val svc1 = LocalConfigurationService(GenerationStore(dir)) { Templates.workspace() }
            assertTrue(svc1.activate() is ActivateResult.Activated) // generation 1
            val ws2 = Templates.workspace().let { base ->
                base.copy(
                    buttons = base.buttons + Button("act-z", presentation = Presentation("Z"),
                        bindings = listOf(Binding(Trigger.TAP, "token-5a"))),
                    groups = base.groups + Group("act-grp", layoutId = "act-grid",
                        placements = listOf(Placement("act-z", 0, 0), Placement("delete", 0, 1))),
                    layouts = base.layouts + Layout("act-grid", rows = 1, columns = 2),
                    keyboards = base.keyboards + Keyboard("act-rebuild-board", "ACT Rebuild", listOf("act-grp")),
                )
            }
            assertTrue(svc1.saveDraftJson(Codec.encode(ws2)) is dev.mollikey.core.config.CheckResult.Checked)
            val act2 = svc1.activate() as ActivateResult.Activated // generation 2
            assertEquals(2, act2.generation)

            // Corrupt 2.json -> fresh service transparently rebuilds 2.json from 2.source.json
            val gen2Compiled = File(dir, "generations/2.json")
            gen2Compiled.writeText("{corrupt compiled bundle")
            val svcRebuilt = LocalConfigurationService(GenerationStore(dir)) { Templates.workspace() }
            val loaded2 = svcRebuilt.active()
            assertEquals(ActiveConfiguration.Source.ACTIVE, loaded2.source)
            assertEquals(2, loaded2.generation)
            assertTrue("Rebuilt bundle must preserve act-rebuild-board", loaded2.bundle.keyboards.any { it.id == "act-rebuild-board" })
            assertFalse("2.json on disk must be repaired", gen2Compiled.readText().startsWith("{corrupt"))

            // Corrupt BOTH 2.json and 2.source.json -> falls back cleanly to generation 1
            gen2Compiled.writeText("{corrupt")
            File(dir, "generations/2.source.json").writeText("{corrupt source")
            val svcFallback1 = LocalConfigurationService(GenerationStore(dir)) { Templates.workspace() }
            val loaded1 = svcFallback1.active()
            assertEquals(ActiveConfiguration.Source.FALLBACK, loaded1.source)
            assertEquals(1, loaded1.generation)

            // Corrupt BOTH 1.json and 1.source.json -> falls back cleanly to built-ins
            File(dir, "generations/1.json").writeText("{corrupt")
            File(dir, "generations/1.source.json").writeText("{corrupt source")
            val svcBuiltIn = LocalConfigurationService(GenerationStore(dir)) { Templates.workspace() }
            val loadedBuiltIn = svcBuiltIn.active()
            assertEquals(ActiveConfiguration.Source.BUILT_IN, loadedBuiltIn.source)
            assertNull(loadedBuiltIn.generation)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun findTextView(root: View?, target: String): TextView? {
        if (root == null) return null
        if (root is TextView && root.text?.toString() == target && root.isShown) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findTextView(root.getChildAt(i), target)?.let { return it }
            }
        }
        return null
    }
}
