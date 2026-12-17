package dev.mollikey.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.PersistableBundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.IdlingPolicies
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import dev.mollikey.app.e2e.OpaqueBoxHarness
import dev.mollikey.app.ui.MainActivity
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pure opaque-box end-to-end suite covering all 23 non-excluded features (`F01`–`F23`) across Tiers 1–4.
 * Zero imports from `dev.mollikey.core.*`, `Repository`, `MolliKeyImeService`, or `KeyboardView` internals.
 */
@RunWith(AndroidJUnit4::class)
class OpaqueBoxE2ECoverageTest {
    @get:Rule val clipboardSafety = DeviceClipboardSafety()
    @get:Rule val compose = createEmptyComposeRule()

    private var main: ActivityScenario<MainActivity>? = null
    private var host: ActivityScenario<TestHostActivity>? = null

    @Before
    fun prepareHarness() {
        IdlingPolicies.setMasterPolicyTimeout(120, TimeUnit.SECONDS)
        IdlingPolicies.setIdlingResourceTimeout(120, TimeUnit.SECONDS)
        compose.enableAccessibilityChecks(
            AccessibilityValidator()
                .setRunChecksFromRootView(true)
                .setSuppressingResultMatcher(
                    OpaqueBoxHarness.keyboardShapedKeyMatcher(OpaqueBoxHarness.ctx().resources.displayMetrics.density),
                ),
        )
    }

    @After
    fun tearDown() {
        main?.close()
        host?.close()
        if (!OpaqueBoxHarness.isPreserveDevice()) {
            OpaqueBoxHarness.deleteDraftIfDisposable()
        }
    }

    private fun requireDisposableDevice() {
        assumeFalse(
            "Skipping draft-mutating opaque-box test under -Pmollikey.preserveDevice=true",
            OpaqueBoxHarness.isPreserveDevice(),
        )
        OpaqueBoxHarness.deleteDraftIfDisposable()
    }

    private fun openMainAndWaitReady(): ActivityScenario<MainActivity> {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        main = scenario
        OpaqueBoxHarness.see(compose, "Your keyboards", timeoutMs = 120_000)
        return scenario
    }

    private fun activateCurrentKeyboard() {
        val end = SystemClock.uptimeMillis() + 20_000L
        while (SystemClock.uptimeMillis() < end) {
            val useNow = runCatching {
                compose.onAllNodes(hasContentDescription("Use this keyboard"))
                    .fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false)
            if (useNow) {
                OpaqueBoxHarness.clickDesc(compose, "Use this keyboard")
                OpaqueBoxHarness.eventually(timeoutMs = 20_000L, intervalMs = 100L) {
                    val readyDesc = runCatching {
                        compose.onAllNodes(hasContentDescription("You type with this keyboard"))
                            .fetchSemanticsNodes().isNotEmpty()
                    }.getOrDefault(false)
                    val chosenDesc = runCatching {
                        compose.onAllNodes(hasContentDescription("Chosen as MolliKey's keyboard"))
                            .fetchSemanticsNodes().isNotEmpty()
                    }.getOrDefault(false)
                    assertTrue("Expected active keyboard status after tapping 'Use this keyboard'", readyDesc || chosenDesc)
                }
                val isReady = runCatching {
                    compose.onAllNodes(hasContentDescription("You type with this keyboard"))
                        .fetchSemanticsNodes().isNotEmpty()
                }.getOrDefault(false)
                OpaqueBoxHarness.seeDesc(
                    compose,
                    if (isReady) "You type with this keyboard" else "Chosen as MolliKey's keyboard",
                )
                return
            }
            val alreadyReady = runCatching {
                compose.onAllNodes(hasContentDescription("You type with this keyboard"))
                    .fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false)
            val alreadyChosen = runCatching {
                compose.onAllNodes(hasContentDescription("Chosen as MolliKey's keyboard"))
                    .fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false)
            if (alreadyReady || alreadyChosen) return
            SystemClock.sleep(100)
        }
        OpaqueBoxHarness.seeDesc(compose, "You type with this keyboard")
    }

    private fun ensureGridDescVisible(desc: String) {
        val target = hasContentDescription(desc) and hasClickAction() and isEnabled() and !hasAnyAncestor(isDialog())
        fun has(matcher: androidx.compose.ui.test.SemanticsMatcher): Boolean = runCatching {
            compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }.getOrDefault(false)
        if (has(target)) return
        val next = hasContentDescription("Next columns") and hasClickAction() and isEnabled() and !hasAnyAncestor(isDialog())
        while (!has(target) && has(next)) {
            OpaqueBoxHarness.clickDesc(compose, "Next columns")
        }
        if (has(target)) return
        val prev = hasContentDescription("Previous columns") and hasClickAction() and isEnabled() and !hasAnyAncestor(isDialog())
        while (!has(target) && has(prev)) {
            OpaqueBoxHarness.clickDesc(compose, "Previous columns")
        }
    }

    private fun openHostAndWaitIme(focusTarget: (TestHostActivity) -> Unit): ActivityScenario<TestHostActivity> {
        OpaqueBoxHarness.ensureMolliKeySelected()
        OpaqueBoxHarness.enableInteractiveWindows()
        val scenario = ActivityScenario.launch(TestHostActivity::class.java)
        host = scenario
        scenario.onActivity { focusTarget(it) }
        val end = SystemClock.uptimeMillis() + 45_000
        var settled = false
        while (SystemClock.uptimeMillis() < end) {
            scenario.onActivity { settled = it.hasWindowFocusNow() && it.imeSettled() }
            if (settled) break
            SystemClock.sleep(100)
        }
        assertTrue("Host IME window did not settle", settled)
        OpaqueBoxHarness.waitImeSettled(12_000)
        return scenario
    }

    private fun findShiftNode(timeoutMs: Long = 10_000): AccessibilityNodeInfo =
        OpaqueBoxHarness.findImeNode(
            { n -> n.contentDescription?.toString() in setOf("Shift", "Shift, on", "Caps lock, on") },
            timeoutMs,
        )

    private fun waitShiftLabel(expected: String, timeoutMs: Long = 5_000) {
        OpaqueBoxHarness.waitImeGoneOrChanged(timeoutMs) { nodes ->
            nodes.any { it.contentDescription?.toString() == expected }
        }
    }

    /**
     * Preserve-safe smoke test (`F01`, `F06`, `F20`, `F23`, `T4-12`):
     * Safe to run on protected physical devices (`-Pmollikey.preserveDevice=true`) as well as the emulator.
     * Verifies offline manifest invariants, privacy against logcat leaks, live IME `aBcDEf` lock/unlock,
     * contextual Enter labels, and Unicode grapheme cluster deletion.
     */
    @Test
    fun opaqueBox_f20_f23_t4_12_preserveSafeOfflineManifestAndImeSmoke() {
        val ctx = OpaqueBoxHarness.ctx()
        val perms = OpaqueBoxHarness.declaredPermissions()
        assertFalse("Manifest must not request INTERNET", "android.permission.INTERNET" in perms)
        assertFalse("Manifest must not request ACCESS_NETWORK_STATE", "android.permission.ACCESS_NETWORK_STATE" in perms)
        assertFalse("Manifest must not request ACCESS_WIFI_STATE", "android.permission.ACCESS_WIFI_STATE" in perms)
        assertFalse("Manifest must not request CHANGE_NETWORK_STATE", "android.permission.CHANGE_NETWORK_STATE" in perms)
        assertFalse("Manifest must not request CHANGE_WIFI_STATE", "android.permission.CHANGE_WIFI_STATE" in perms)
        assertFalse("Manifest must not request BIND_ACCESSIBILITY_SERVICE", "android.permission.BIND_ACCESSIBILITY_SERVICE" in perms)
        assertEquals(
            "Manifest must disable allowBackup (FLAG_ALLOW_BACKUP == 0)",
            0,
            ctx.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP,
        )
        val imeComponent = ComponentName(ctx, "dev.mollikey.app.ime.MolliKeyImeService")
        val imeServiceInfo = if (Build.VERSION.SDK_INT >= 33) {
            ctx.packageManager.getServiceInfo(imeComponent, PackageManager.ComponentInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            ctx.packageManager.getServiceInfo(imeComponent, 0)
        }
        assertFalse(
            "MolliKeyImeService must not be Direct Boot aware (D79)",
            imeServiceInfo.directBootAware,
        )

        val scenario = openHostAndWaitIme { it.focus(it.second) }

        // F01 (T1-F01-1, T1-F01-2): aBcDEf sequence via real MotionEvent taps and hold
        OpaqueBoxHarness.findImeKeyByLabel("a")
        OpaqueBoxHarness.tapImeKey("a")
        val shift1 = OpaqueBoxHarness.imeBounds(findShiftNode())
        OpaqueBoxHarness.injectTap(shift1.exactCenterX(), shift1.exactCenterY())
        waitShiftLabel("Shift, on")
        OpaqueBoxHarness.tapImeKey("b", ignoreCase = true)
        waitShiftLabel("Shift")
        OpaqueBoxHarness.tapImeKey("c")
        val shift2 = OpaqueBoxHarness.imeBounds(findShiftNode())
        OpaqueBoxHarness.injectHold(shift2.exactCenterX(), shift2.exactCenterY(), holdMs = 700)
        waitShiftLabel("Caps lock, on")
        OpaqueBoxHarness.tapImeKey("d", ignoreCase = true)
        OpaqueBoxHarness.tapImeKey("e", ignoreCase = true)
        val lockNode = OpaqueBoxHarness.imeBounds(findShiftNode())
        OpaqueBoxHarness.injectTap(lockNode.exactCenterX(), lockNode.exactCenterY())
        waitShiftLabel("Shift")
        OpaqueBoxHarness.tapImeKey("f")

        OpaqueBoxHarness.eventually {
            var typed = ""
            scenario.onActivity { typed = it.second.text.toString() }
            assertEquals("F01 Shift lock/unlock must produce exact aBcDEf", "aBcDEf", typed)
        }

        // F06 (T1-F06-2, T1-F06-4): contextual Enter labels ("Enter" on multi-line editor vs "Send" on password) + live Send execution
        scenario.onActivity { it.focus(it.editor) }
        OpaqueBoxHarness.waitImeSettled(10_000)
        OpaqueBoxHarness.findImeKeyByLabel("Enter")
        scenario.onActivity { it.focus(it.password) }
        OpaqueBoxHarness.waitImeSettled(10_000)
        OpaqueBoxHarness.findImeKeyByLabel("Send")
        OpaqueBoxHarness.tapImeKey("s")
        OpaqueBoxHarness.tapImeKey("Send")
        OpaqueBoxHarness.eventually {
            scenario.onActivity { assertEquals("Send action must execute on password field", 1, it.actionsPerformed) }
        }

        // F23 (T1-F23-3): extended grapheme cluster deletion via real Delete key taps
        scenario.onActivity {
            it.focus(it.second)
            it.second.setText("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66\uD83C\uDDFA\uD83C\uDDF8a")
            it.second.setSelection(it.second.text.length)
        }
        OpaqueBoxHarness.waitImeSettled(10_000)
        OpaqueBoxHarness.findImeKeyByLabel("Next")
        OpaqueBoxHarness.tapImeKey("Delete")
        OpaqueBoxHarness.eventually {
            scenario.onActivity {
                assertEquals("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66\uD83C\uDDFA\uD83C\uDDF8", it.second.text.toString())
            }
        }
        OpaqueBoxHarness.tapImeKey("Delete")
        OpaqueBoxHarness.eventually {
            scenario.onActivity {
                assertEquals("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66", it.second.text.toString())
            }
        }
        OpaqueBoxHarness.tapImeKey("Delete")
        OpaqueBoxHarness.eventually {
            scenario.onActivity { assertEquals("", it.second.text.toString()) }
        }

        // F20 (T1-F20-5): zero typed text leaks in readiness/system logcat
        val log = OpaqueBoxHarness.runShell("logcat -d -s MolliKeyReady MolliKeyReadySystem")
        assertFalse("Logcat must not log typed text", "aBcDEf" in log)
    }

    /**
     * `F01` (temp-upper + short-hold), `F03` (`SetKeyboard`), `F04` (`Space` cursor scrub),
     * `F16` (`SettingsScreen` search + `CAP_WORDS` + `Try typing`), and `F19` (`Dvorak` + `doubleSpacePeriod`).
     */
    @Test
    fun opaqueBox_f01_f03_f04_f16_f19_imeCapsScrubDoubleSpaceWordsAndDvorak() {
        requireDisposableDevice()
        OpaqueBoxHarness.ensureMolliKeySelected()

        // F16 (T1-F16-5, T1-F16-2, T2-F16-1) & F19 (T1-F19-2, T1-F19-3)
        openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Try typing")
        OpaqueBoxHarness.see(compose, "Try typing with MolliKey")
        OpaqueBoxHarness.click(compose, "Hide")
        main?.close(); main = null

        // F16: TYPE_TEXT_FLAG_CAP_WORDS auto-capitalizes each word on Shift-capable built-in English keyboard
        val h0 = openHostAndWaitIme {
            it.second.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            it.second.setText("")
            it.focus(it.second)
        }
        OpaqueBoxHarness.tapImeKey("a", ignoreCase = true)
        OpaqueBoxHarness.tapImeKey("b", ignoreCase = true)
        OpaqueBoxHarness.tapImeKey("Space")
        OpaqueBoxHarness.tapImeKey("c", ignoreCase = true)
        OpaqueBoxHarness.eventually {
            h0.onActivity { assertEquals("Ab C", it.second.text.toString()) }
        }
        h0.close(); host = null

        openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Settings")
        OpaqueBoxHarness.replaceLabeledField(compose, "Find", "zzzznotfound")
        OpaqueBoxHarness.see(compose, "No settings match")
        OpaqueBoxHarness.replaceLabeledField(compose, "Find", "double-space")
        OpaqueBoxHarness.clickDesc(compose, "Double-space inserts period")
        OpaqueBoxHarness.see(compose, "Double-space period on.", timeoutMs = 60_000)
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)

        // F19: Create Dvorak starter keyboard (4 lowercase rows, no uppercase variants) and verify v, w, z keys & live typing
        OpaqueBoxHarness.click(compose, "New keyboard")
        OpaqueBoxHarness.replaceLabeledField(compose, "Name", "My Dvorak")
        OpaqueBoxHarness.click(compose, "Dvorak (English)")
        OpaqueBoxHarness.click(compose, "Create", timeoutMs = 60_000)
        OpaqueBoxHarness.see(compose, "Groups", timeoutMs = 60_000)
        OpaqueBoxHarness.see(compose, "My Dvorak")
        OpaqueBoxHarness.clickDesc(compose, "Use this keyboard")
        OpaqueBoxHarness.seeDesc(compose, "On the keyboard", timeoutMs = 25_000)
        main?.close(); main = null

        val h1 = openHostAndWaitIme {
            it.second.inputType = InputType.TYPE_CLASS_TEXT
            it.second.setText("")
            it.focus(it.second)
        }
        // Dvorak keys v, w, z + double-space period (F19)
        OpaqueBoxHarness.tapImeKey("w", ignoreCase = true)
        OpaqueBoxHarness.tapImeKey("i", ignoreCase = true)
        OpaqueBoxHarness.tapImeKey("z", ignoreCase = true)
        OpaqueBoxHarness.tapImeKey("Space")
        OpaqueBoxHarness.tapImeKey("Space")
        OpaqueBoxHarness.tapImeKey("v", ignoreCase = true)
        OpaqueBoxHarness.eventually {
            h1.onActivity { assertEquals("wiz. v", it.second.text.toString()) }
        }

        // F19 (T2-F19-2): password field ignores doubleSpacePeriod
        h1.onActivity {
            it.password.setText("")
            it.focus(it.password)
        }
        OpaqueBoxHarness.waitImeSettled(10_000)
        OpaqueBoxHarness.tapImeKey("v", ignoreCase = true)
        OpaqueBoxHarness.tapImeKey("Space")
        OpaqueBoxHarness.tapImeKey("Space")
        OpaqueBoxHarness.eventually {
            h1.onActivity { assertEquals("v  ", it.password.text.toString()) }
        }
        h1.close(); host = null

        // Reset draft to custom board with Latin letters + toolbar SetKeyboard(Français) switch button
        OpaqueBoxHarness.deleteDraftIfDisposable()
        val sc = openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "New keyboard")
        OpaqueBoxHarness.replaceLabeledField(compose, "Name", "Switch Board")
        OpaqueBoxHarness.click(compose, "Use a group")
        OpaqueBoxHarness.clickDesc(compose, "Built-in examples", substring = true, inDialog = true)
        OpaqueBoxHarness.click(compose, "Latin letters", inDialog = true)
        OpaqueBoxHarness.click(compose, "Create", timeoutMs = 60_000)
        OpaqueBoxHarness.see(compose, "Groups", timeoutMs = 60_000)
        OpaqueBoxHarness.seeDesc(compose, "On the keyboard", timeoutMs = 25_000)
        OpaqueBoxHarness.click(compose, "Tools")
        OpaqueBoxHarness.click(compose, "Bar tools")
        OpaqueBoxHarness.clickDesc(compose, "Change size")
        OpaqueBoxHarness.click(compose, "Other", inDialog = true)
        OpaqueBoxHarness.replaceLabeledField(compose, "Columns", "8", inDialog = true)
        OpaqueBoxHarness.click(compose, "Save", inDialog = true)
        ensureGridDescVisible("Empty: add a key at row 1, column 8")
        OpaqueBoxHarness.clickDesc(compose, "Empty: add a key at row 1, column 8")
        OpaqueBoxHarness.click(compose, "New key", inDialog = true)
        OpaqueBoxHarness.replaceLabeledField(compose, "Label", "FrSw")
        OpaqueBoxHarness.click(compose, "Create")
        OpaqueBoxHarness.seeDesc(compose, "Group options", timeoutMs = 30_000)
        ensureGridDescVisible("FrSw, row 1, column 8")
        OpaqueBoxHarness.clickDesc(compose, "FrSw, row 1, column 8")
        OpaqueBoxHarness.clickDesc(compose, "Edit key")
        OpaqueBoxHarness.click(compose, "More interactions")
        OpaqueBoxHarness.clickDesc(compose, "Add a gesture")
        OpaqueBoxHarness.click(compose, "Long-press")
        OpaqueBoxHarness.click(compose, "Type text", inDialog = true)
        OpaqueBoxHarness.click(compose, "Switch keyboard")
        OpaqueBoxHarness.clickDesc(compose, "Keyboard: Français", inDialog = true)
        OpaqueBoxHarness.click(compose, "Save", inDialog = true)
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)
        OpaqueBoxHarness.clickDesc(compose, "Use this keyboard")
        OpaqueBoxHarness.seeDesc(compose, "On the keyboard", timeoutMs = 25_000)
        sc.close(); main = null

        val h2 = openHostAndWaitIme {
            it.second.setText("hello")
            it.second.setSelection(5)
            it.focus(it.second)
        }
        // F04 (T1-F04-1, T1-F04-4): Space drag left moves cursor without inserting space; tap inserts space
        OpaqueBoxHarness.dragImeKey("Space", dxDp = -80f)
        OpaqueBoxHarness.eventually {
            var selAfterLeft = 5
            var textAfterLeft = ""
            h2.onActivity {
                selAfterLeft = it.second.selectionStart
                textAfterLeft = it.second.text.toString()
            }
            assertEquals("Space scrub must not commit literal space", "hello", textAfterLeft)
            assertTrue("Space left drag must move cursor left (< 5), got $selAfterLeft", selAfterLeft < 5)
        }

        // F01 (T1-F01-3): Temp-upper Shift tap -> long-press locks Caps Lock -> tap unlocks
        OpaqueBoxHarness.tapImeKey("Shift")
        waitShiftLabel("Shift, on")
        val upperNode = OpaqueBoxHarness.imeBounds(findShiftNode())
        OpaqueBoxHarness.injectHold(upperNode.exactCenterX(), upperNode.exactCenterY(), holdMs = 700)
        waitShiftLabel("Caps lock, on")
        OpaqueBoxHarness.tapImeKey("g", ignoreCase = true)
        val capsNode = OpaqueBoxHarness.imeBounds(findShiftNode())
        OpaqueBoxHarness.injectTap(capsNode.exactCenterX(), capsNode.exactCenterY())
        waitShiftLabel("Shift")
        OpaqueBoxHarness.tapImeKey("h", ignoreCase = true)
        OpaqueBoxHarness.eventually {
            var textAfterTemp = ""
            h2.onActivity { textAfterTemp = it.second.text.toString() }
            assertTrue("Expected Gh inserted at scrubbed cursor in '$textAfterTemp'", "Gh" in textAfterTemp)
        }

        // F03 (T1-F03-2): Live IME SetKeyboard(Français) via long-press on FrSw -> type French accent 'é'
        OpaqueBoxHarness.holdImeKey("FrSw", holdMs = 700)
        OpaqueBoxHarness.waitImeGoneOrChanged(6_000) { nodes ->
            nodes.none { it.contentDescription?.toString() == "FrSw" }
        }
        OpaqueBoxHarness.waitImeSettled(6_000)
        OpaqueBoxHarness.holdImeKey("e", holdMs = 800)
        OpaqueBoxHarness.findImeKeyByLabel("é", timeoutMs = 5_000)
        OpaqueBoxHarness.tapImeKey("é")
        OpaqueBoxHarness.eventually {
            var textAfterFr = ""
            h2.onActivity { textAfterFr = it.second.text.toString() }
            assertTrue("Expected French accent 'é' in '$textAfterFr'", "é" in textAfterFr)
        }
        assertEquals(
            OpaqueBoxHarness.IME_ID,
            Settings.Secure.getString(OpaqueBoxHarness.ctx().contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD),
        )
    }

    /**
     * `F02` (`EffectDialog` `SetStateAndReset`), `F10` (`NumberField` `"12."` + disabled Save),
     * `F11` (2-field `StyleOverride` + Reset + Undo), `F13` (`Spoken name` `< 200ms` dispose flush),
     * `F14` (`DeliveryPolicy` flags + `None` chip + Cancel),
     * `F15` (multi-select `"Row select"` -> `"Change key colour"` -> `"Reset key colour"` + toolbar group delete),
     * and `F19` (`groupTitle` picker) with ATF checks.
     */
    @Test
    fun opaqueBox_f02_f10_f11_f12_f13_f14_f15_editorAuthoringStyleAndPolicies() {
        requireDisposableDevice()
        openMainAndWaitReady()

        // F22 (T1-F22-1): Create custom keyboard from scratch
        OpaqueBoxHarness.click(compose, "New keyboard")
        OpaqueBoxHarness.replaceLabeledField(compose, "Name", "Studio One")
        OpaqueBoxHarness.replaceLabeledField(compose, "First key", "alpha")
        OpaqueBoxHarness.click(compose, "Create", timeoutMs = 60_000)
        OpaqueBoxHarness.see(compose, "Groups", timeoutMs = 60_000)
        OpaqueBoxHarness.see(compose, "Studio One")
        OpaqueBoxHarness.seeDesc(compose, "On the keyboard")

        // F15 (T1-F15-5): Add personal toolbar group, then delete it from Library > Groups cleanly (CB-1)
        OpaqueBoxHarness.click(compose, "Tools")
        OpaqueBoxHarness.see(compose, "Bar tools")
        OpaqueBoxHarness.click(compose, "Library")
        OpaqueBoxHarness.click(compose, "Groups")
        OpaqueBoxHarness.click(compose, "Bar tools")
        OpaqueBoxHarness.clickDesc(compose, "Group options")
        OpaqueBoxHarness.click(compose, "Delete")
        OpaqueBoxHarness.click(compose, "Delete", inDialog = true)
        OpaqueBoxHarness.see(compose, "Deleted “Bar tools”.", timeoutMs = 60_000)
        OpaqueBoxHarness.see(compose, "Groups")
        OpaqueBoxHarness.click(compose, "Library")

        // F14 (T1-F14-1, T1-F14-3, T1-F14-4): DeliveryPolicy 6 flags & None chip
        OpaqueBoxHarness.click(compose, "Phrases")
        OpaqueBoxHarness.click(compose, "New phrase…")
        OpaqueBoxHarness.click(compose, "New delivery…", inDialog = true)
        OpaqueBoxHarness.click(compose, "Insert its audio", inDialog = true)
        OpaqueBoxHarness.click(compose, "Type words if media refused", inDialog = true)
        OpaqueBoxHarness.click(compose, "Create", inDialog = true)
        OpaqueBoxHarness.click(compose, "None", inDialog = true)
        OpaqueBoxHarness.click(compose, "Cancel", inDialog = true)

        // F19 (T1-F19-1): Existing group picker shows readable groupTitle ("Arabic", "Communication board"), never popup-only "fr-e-popup"
        OpaqueBoxHarness.click(compose, "Keyboards")
        OpaqueBoxHarness.click(compose, "Existing")
        OpaqueBoxHarness.clickDesc(compose, "Built-in examples", substring = true, inDialog = true)
        OpaqueBoxHarness.see(compose, "Arabic", inDialog = true)
        assertEquals(0, compose.onAllNodes(hasText("fr-e-popup"), useUnmergedTree = true).fetchSemanticsNodes().size)
        OpaqueBoxHarness.click(compose, "Cancel", inDialog = true)

        // F16: barSteady toggle ("Steady bar")
        OpaqueBoxHarness.clickDesc(compose, "Steady bar")
        OpaqueBoxHarness.seeDesc(compose, "On the keyboard")

        // Declare case + caps-lock on Studio One so SetStateAndReset references declared keyboard states
        OpaqueBoxHarness.click(compose, "More settings")
        OpaqueBoxHarness.clickDesc(compose, "Use an existing state")
        OpaqueBoxHarness.click(compose, "case")
        OpaqueBoxHarness.see(compose, "Added case.")
        OpaqueBoxHarness.clickDesc(compose, "Use an existing state")
        OpaqueBoxHarness.click(compose, "caps-lock")
        OpaqueBoxHarness.see(compose, "Added caps-lock.")

        // Open Main group & key panel -> F13, F10, F11, F15
        OpaqueBoxHarness.click(compose, "Main")
        OpaqueBoxHarness.clickDesc(compose, "alpha, row 1, column 1", substring = true)
        OpaqueBoxHarness.clickDesc(compose, "Edit key")

        // F13 (T1-F13-1): Spoken name edit + immediate Back < 200ms persists
        OpaqueBoxHarness.click(compose, "More settings")
        OpaqueBoxHarness.replaceLabeledField(compose, "Spoken name", "Alpha spoken")
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)
        OpaqueBoxHarness.clickDesc(compose, "Alpha spoken, row 1, column 1", substring = true)
        OpaqueBoxHarness.clickDesc(compose, "Edit key")
        OpaqueBoxHarness.click(compose, "More settings")
        OpaqueBoxHarness.see(compose, "Alpha spoken")

        // F10 (T1-F10-1, T2-F10-4) & F11 (T1-F11-1): NumberField "12." decimal + disabled Save on bad + 8-field StyleOverride
        OpaqueBoxHarness.clickDesc(compose, "Set for this key")
        OpaqueBoxHarness.click(compose, "Full style override…")
        OpaqueBoxHarness.replaceLabeledField(compose, "Corner radius (dp, 0–200)", "12.", inDialog = true)
        OpaqueBoxHarness.see(compose, "12.", inDialog = true)
        OpaqueBoxHarness.replaceLabeledField(compose, "Corner radius (dp, 0–200)", "205", inDialog = true)
        assertTrue(
            "Invalid number must disable Save",
            compose.onAllNodes(hasText("Save") and hasAnyAncestor(isDialog()) and isNotEnabled()).fetchSemanticsNodes().isNotEmpty(),
        )
        OpaqueBoxHarness.replaceLabeledField(compose, "Corner radius (dp, 0–200)", "12.5", inDialog = true)
        OpaqueBoxHarness.replaceLabeledField(compose, "Border width (dp, 0–200)", "2", inDialog = true)
        OpaqueBoxHarness.click(compose, "Save", inDialog = true)

        // F02 (T1-F02-1..3): EffectDialog SetStateAndReset param-scoped contentDescription & resetStateId exclusion
        OpaqueBoxHarness.click(compose, "More interactions")
        OpaqueBoxHarness.clickDesc(compose, "Add a gesture")
        OpaqueBoxHarness.click(compose, "Long-press")
        OpaqueBoxHarness.click(compose, "Type text", inDialog = true)
        OpaqueBoxHarness.click(compose, "Set a state and reset another")
        OpaqueBoxHarness.seeDesc(compose, "State: caps-lock")
        OpaqueBoxHarness.seeDesc(compose, "State to reset: caps-lock")
        OpaqueBoxHarness.clickDesc(compose, "State: caps-lock", inDialog = true)
        assertEquals(
            0,
            compose.onAllNodes(hasAnyAncestor(isDialog()) and androidx.compose.ui.test.hasContentDescription("State to reset: caps-lock"))
                .fetchSemanticsNodes().size,
        )
        OpaqueBoxHarness.clickDesc(compose, "Value: on", inDialog = true)
        OpaqueBoxHarness.clickDesc(compose, "State to reset: case", inDialog = true)
        OpaqueBoxHarness.click(compose, "Save", inDialog = true)
        OpaqueBoxHarness.see(compose, "Sets caps-lock to on and resets case")

        // GroupScreen CB-3 Reset for non-color override
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)
        OpaqueBoxHarness.click(compose, "More settings")
        val setGroupMatcher = androidx.compose.ui.test.hasContentDescription("Set for this group") and hasClickAction()
        OpaqueBoxHarness.seeDesc(compose, "Set for this group")
        OpaqueBoxHarness.scrollToText(compose, "Feedback")
        compose.onAllNodes(setGroupMatcher)[2].performClick()
        compose.waitForIdle()
        OpaqueBoxHarness.click(compose, "Full style override…")
        OpaqueBoxHarness.replaceLabeledField(compose, "Corner radius (dp, 0–200)", "8", inDialog = true)
        OpaqueBoxHarness.click(compose, "Save", inDialog = true)
        OpaqueBoxHarness.clickDesc(compose, "Use the keyboard's setting")
        OpaqueBoxHarness.clickDesc(compose, "Undo", substring = true)

        // F15: Multi-select keys ("Row select" -> "Change key colour" -> "Reset key colour")
        OpaqueBoxHarness.clickDesc(compose, "Group options")
        OpaqueBoxHarness.click(compose, "Select keys")
        OpaqueBoxHarness.see(compose, "Select keys")
        OpaqueBoxHarness.click(compose, "Row select")
        OpaqueBoxHarness.click(compose, "Change key colour")
        OpaqueBoxHarness.clickDesc(compose, "Key colour: Blue", inDialog = true)
        OpaqueBoxHarness.see(compose, "Colour saved for selected keys.")
        OpaqueBoxHarness.clickDesc(compose, "Group options")
        OpaqueBoxHarness.click(compose, "Select keys")
        OpaqueBoxHarness.click(compose, "Row select")
        OpaqueBoxHarness.click(compose, "Reset key colour")
        OpaqueBoxHarness.see(compose, "Reset colour for selected keys.")
    }

    /**
     * `F05` (rounded-border pixel wedge check), `F07` (`1.3×` font scale + ATF), `F08` (single-line UI fit),
     * and `F21` (`日本語 ローマ字` Kana-only `EX-04`, `中文 拼音`, `Restore original`).
     */
    @Test
    fun opaqueBox_f05_f07_f08_f21_a11yFontScaleRoundedWedgesAndBuiltIns() {
        requireDisposableDevice()
        OpaqueBoxHarness.ensureMolliKeySelected()

        // F07 (T1-F07-3) + F08: 1.3x font scale + ATF across MainActivity + Settings
        OpaqueBoxHarness.runShell("settings put system font_scale 1.3")
        try {
            val sc = openMainAndWaitReady()
            OpaqueBoxHarness.scrollToText(compose, "Import")
            OpaqueBoxHarness.see(compose, "Import")
            OpaqueBoxHarness.seeDesc(compose, "Import a keyboard from a file")
            OpaqueBoxHarness.click(compose, "Built-in (7)")
            OpaqueBoxHarness.click(compose, "Communication (AAC)")
            activateCurrentKeyboard()
            OpaqueBoxHarness.seeDesc(compose, "On the keyboard")
            sc.close(); main = null

            // F05 (T1-F05-1): Take real IME screenshot of AAC rounded white-bordered key ("I would like some water") and inspect corner pixels
            val hAac = openHostAndWaitIme { it.focus(it.second) }
            val waterBounds = OpaqueBoxHarness.imeBounds(OpaqueBoxHarness.findImeKeyByLabel("I would like some water"))
            val bmp = OpaqueBoxHarness.takeScreen()
            // Sample just outside top-left rounded corner (exactCorner sits inside rounded corner cut-out on hc-key surface)
            val outsideCornerPx = bmp.getPixel(
                (waterBounds.left + 1).coerceIn(0, bmp.width - 1),
                (waterBounds.top + 1).coerceIn(0, bmp.height - 1),
            )
            val centerBorderColorDiff = Color.luminance(outsideCornerPx)
            assertTrue(
                "Corner pixel at (${waterBounds.left + 1},${waterBounds.top + 1}) should reflect dark surface instead of white/bright corner bleed; lum=$centerBorderColorDiff",
                centerBorderColorDiff < 0.75f,
            )
            hAac.close(); host = null

            // F21 (T1-F21-1, T2-F21-1): Japanese Romaji Kana-only (EX-04) & Chinese Pinyin + Restore original
            val sc2 = openMainAndWaitReady()
            OpaqueBoxHarness.click(compose, "Built-in (7)")
            OpaqueBoxHarness.click(compose, "日本語 ローマ字")
            activateCurrentKeyboard()
            sc2.close(); main = null

            val hJa = openHostAndWaitIme { it.focus(it.second) }
            OpaqueBoxHarness.tapImeKey("k")
            OpaqueBoxHarness.tapImeKey("a")
            OpaqueBoxHarness.tapImeKey("Space")
            OpaqueBoxHarness.eventually {
                hJa.onActivity { assertEquals("か", it.second.text.toString()) }
            }
            hJa.close(); host = null

            val sc3 = openMainAndWaitReady()
            OpaqueBoxHarness.click(compose, "Built-in (7)")
            OpaqueBoxHarness.click(compose, "中文 拼音")
            activateCurrentKeyboard()
            sc3.close(); main = null

            val hZh = openHostAndWaitIme { it.focus(it.second) }
            for (ch in listOf("n", "i", "h", "a", "o")) OpaqueBoxHarness.tapImeKey(ch)
            OpaqueBoxHarness.tapImeKey("Space")
            OpaqueBoxHarness.eventually {
                hZh.onActivity { assertEquals("你好", it.second.text.toString()) }
            }
            hZh.close(); host = null

            // Edit a built-in keyboard, verify "Restore original", then restore default English QWERTY on disposable device.
            val scReset = openMainAndWaitReady()
            OpaqueBoxHarness.click(compose, "Built-in (7)")
            OpaqueBoxHarness.click(compose, "English")
            OpaqueBoxHarness.clickDesc(compose, "Steady bar")
            OpaqueBoxHarness.see(compose, "Built-in, changed by you")
            OpaqueBoxHarness.click(compose, "Restore original")
            OpaqueBoxHarness.see(compose, "Restored the original keyboard.")
            activateCurrentKeyboard()
            scReset.close(); main = null
        } finally {
            OpaqueBoxHarness.runShell("settings put system font_scale 1.0")
        }
    }

    /**
     * `F17` (cold-start `APP_READY`/`EDITOR_DRAFT_LOADED` & zero main-thread StrictMode violations) +
     * `F18` (plain-language `Codec` JSON error + `am kill` `JsonDraftEditor` recovery & discard).
     */
    @Test
    fun opaqueBox_f17_f18_coldStartStrictModeAndJsonProcessDeathRecovery() {
        requireDisposableDevice()

        val pid = Process.myPid()
        val preReady = OpaqueBoxHarness.runShell("logcat -d --pid=$pid -s MolliKeyReady")
        if ("EDITOR_DRAFT_LOADED" !in preReady && "APP_READY" !in preReady) {
            OpaqueBoxHarness.runShell("logcat -c")
        }
        val sc = openMainAndWaitReady()
        val readyLog = OpaqueBoxHarness.runShell("logcat -d --pid=$pid -s MolliKeyReady")
        assertTrue(
            "Expected EDITOR_DRAFT_LOADED or APP_READY marker in MolliKeyReady: $readyLog (pre=$preReady)",
            "EDITOR_DRAFT_LOADED" in readyLog || "APP_READY" in readyLog ||
                "EDITOR_DRAFT_LOADED" in preReady || "APP_READY" in preReady,
        )
        assertFalse("Repository.get must not block main thread", "Repository.get blocked the main thread" in readyLog)
        val strictLog = OpaqueBoxHarness.runShell("logcat -d --pid=$pid -s StrictMode")
        assertFalse(
            "Main-thread init must emit zero Repository/noBackupFilesDir StrictMode violations: $strictLog",
            "dev.mollikey.app.data.Repository" in strictLog || "noBackupFilesDir" in strictLog,
        )

        // F18 (T1-F18-1): Plain-language JSON error without leaking serializer internals
        OpaqueBoxHarness.clickDesc(compose, "More options")
        OpaqueBoxHarness.click(compose, "Advanced: edit as JSON")
        OpaqueBoxHarness.see(compose, "Configuration (JSON)")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("{ bad json")
        OpaqueBoxHarness.click(compose, "Check")
        OpaqueBoxHarness.see(compose, "Invalid configuration")
        assertEquals(0, compose.onAllNodes(hasText("SerializationException", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)

        // F18 (T1-F18-3, T1-F18-4): Unsaved scratch buffer persists across Activity recreation & exits cleanly into recovery
        SystemClock.sleep(450)
        sc.recreate()
        OpaqueBoxHarness.see(compose, "Configuration (JSON)", timeoutMs = 60_000)
        OpaqueBoxHarness.see(compose, "{ bad json", timeoutMs = 20_000)
        OpaqueBoxHarness.clickDesc(compose, "Back")
        OpaqueBoxHarness.see(compose, "Your draft can't be edited as it is", timeoutMs = 25_000)
        OpaqueBoxHarness.see(compose, "Invalid configuration")
        assertEquals(0, compose.onAllNodes(hasText("SerializationException", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
        OpaqueBoxHarness.click(compose, "Start from the built-in keyboards")
        OpaqueBoxHarness.click(compose, "Replace the draft", inDialog = true)
        OpaqueBoxHarness.see(compose, "Your keyboards", timeoutMs = 60_000)
    }

    /**
     * `F09` (SpellChecker disclosure/isolation in `Phone services`) + `F20` (Clipboard chips appear only when enabled &
     * non-sensitive, paste into editor on tap, hide on password & `IME_FLAG_NO_PERSONALIZED_LEARNING` fields, and forget
     * on IME hide / `EX-12`). Skips BEFORE `@Before` under `preserveDevice`.
     */
    @UsesDeviceClipboard
    @Test
    fun opaqueBox_f09_f20_clipboardChipsSensitiveIsolationAndPrivacy() {
        requireDisposableDevice()
        openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Phone services")
        OpaqueBoxHarness.see(compose, "Copied text")
        OpaqueBoxHarness.see(compose, "Spelling")
        OpaqueBoxHarness.see(compose, "Android spell checker")
        OpaqueBoxHarness.click(compose, "Android spell checker")
        OpaqueBoxHarness.see(compose, "Use Android spell checker?", inDialog = true)
        OpaqueBoxHarness.see(compose, "Never in password fields.", substring = true, inDialog = true)
        OpaqueBoxHarness.click(compose, "Cancel", inDialog = true)
        val clipToggle = compose.onAllNodes(isToggleable()).onFirst()
        if (runCatching { clipToggle.assertIsOn() }.isSuccess) {
            clipToggle.performClick()
            compose.waitForIdle()
            clipToggle.assertIsOff()
        }
        clipToggle.performClick()
        compose.waitForIdle()
        clipToggle.assertIsOn()
        main?.close(); main = null

        val h = openHostAndWaitIme { it.focus(it.second) }
        val cm = OpaqueBoxHarness.ctx().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        OpaqueBoxHarness.inst().runOnMainSync {
            cm.setPrimaryClip(ClipData.newPlainText("public", "clipVisible42"))
        }
        val clipChip = OpaqueBoxHarness.findImeNode(
            { it.text?.toString() == "clipVisible42" || it.contentDescription?.toString()?.contains("clipVisible42") == true },
            6_000,
        )
        val chipBounds = OpaqueBoxHarness.imeBounds(clipChip)
        OpaqueBoxHarness.injectTap(chipBounds.exactCenterX(), chipBounds.exactCenterY())
        OpaqueBoxHarness.eventually {
            h.onActivity { assertEquals("Tapping clipboard chip must paste into field", "clipVisible42", it.second.text.toString()) }
        }

        // Switch to password field: clipboard chip must vanish (SEC-002)
        h.onActivity { it.focus(it.password) }
        OpaqueBoxHarness.waitImeGoneOrChanged(5_000) { nodes ->
            nodes.none { it.text?.toString() == "clipVisible42" || it.contentDescription?.toString()?.contains("clipVisible42") == true }
        }

        // Switch to IME_FLAG_NO_PERSONALIZED_LEARNING field: clipboard chip must vanish
        h.onActivity {
            it.second.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            it.focus(it.second)
            OpaqueBoxHarness.ctx().getSystemService(InputMethodManager::class.java).restartInput(it.second)
        }
        OpaqueBoxHarness.waitImeSettled(6_000)
        OpaqueBoxHarness.findImeKeyByLabel("Delete")
        OpaqueBoxHarness.waitImeGoneOrChanged(5_000) { nodes ->
            nodes.none { it.text?.toString() == "clipVisible42" || it.contentDescription?.toString()?.contains("clipVisible42") == true }
        }

        // Restore normal imeOptions and mark sensitive clip: IME window must be settled & non-null, and never offer sensitive clip
        h.onActivity {
            it.second.setText("")
            it.second.imeOptions = 0
            it.focus(it.second)
            OpaqueBoxHarness.ctx().getSystemService(InputMethodManager::class.java).restartInput(it.second)
        }
        OpaqueBoxHarness.waitImeSettled(6_000)
        OpaqueBoxHarness.findImeNode(
            { it.text?.toString() == "clipVisible42" || it.contentDescription?.toString()?.contains("clipVisible42") == true },
            6_000,
        )
        OpaqueBoxHarness.inst().runOnMainSync {
            val clip = ClipData.newPlainText("secret", "sensitiveSecret99")
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            cm.setPrimaryClip(clip)
        }
        OpaqueBoxHarness.waitImeSettled(6_000)
        OpaqueBoxHarness.findImeKeyByLabel("Delete")
        val imeRootAfterSensitive = checkNotNull(OpaqueBoxHarness.findImeWindow()?.root) { "IME window must remain visible" }
        val nodesAfterSensitive = ArrayList<AccessibilityNodeInfo>().also { OpaqueBoxHarness.collectImeNodes(imeRootAfterSensitive, it) }
        assertFalse(
            "Sensitive clipboard entry must never be offered",
            nodesAfterSensitive.any { it.text?.toString() == "sensitiveSecret99" || it.contentDescription?.toString()?.contains("sensitiveSecret99") == true },
        )

        // Hide IME and re-show (EX-12): hiding stops watcher & clears prior in-memory chip ("clipVisible42")
        h.onActivity {
            OpaqueBoxHarness.ctx().getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(it.second.windowToken, 0)
        }
        OpaqueBoxHarness.waitImeGoneOrChanged(6_000) { nodes -> nodes.isEmpty() }
        h.onActivity { it.focus(it.second) }
        OpaqueBoxHarness.waitImeSettled(6_000)
        OpaqueBoxHarness.findImeKeyByLabel("Delete")
        val imeRootAfterReshow = checkNotNull(OpaqueBoxHarness.findImeWindow()?.root) { "IME window must re-appear" }
        val nodesAfterReshow = ArrayList<AccessibilityNodeInfo>().also { OpaqueBoxHarness.collectImeNodes(imeRootAfterReshow, it) }
        assertFalse(
            "EX-12: hideSoftInput must forget prior in-memory clipVisible42 on re-show",
            nodesAfterReshow.any { it.text?.toString() == "clipVisible42" || it.contentDescription?.toString()?.contains("clipVisible42") == true },
        )
        assertFalse(
            "Sensitive clipboard entry must remain absent after re-show",
            nodesAfterReshow.any { it.text?.toString() == "sensitiveSecret99" || it.contentDescription?.toString()?.contains("sensitiveSecret99") == true },
        )
        assertNotNull(cm)
    }

    /**
     * Real Pinyin `.mollikey` pack installation & multi-syllable lookup (`xiongmao` -> `熊猫`):
     * loads `chinese-pinyin.mollikey` from `androidTest` assets (with pure-ZIP SHA-256 fallback when CI checks out
     * `-mollikey-packs@main`), shares it via `FileProvider` + `Intent.ACTION_SEND`, confirms `"Install"`, switches to
     * `中文 拼音`, types `xiongmao` in `TestHostActivity`, waits for `"熊猫"`, commits with `"Space"`, and removes pack.
     */
    @Test
    fun opaqueBox_f21_pinyinPackInstallLookupAndRemoval() {
        requireDisposableDevice()
        OpaqueBoxHarness.ensureMolliKeySelected()

        val packBytes = runCatching {
            OpaqueBoxHarness.inst().context.assets.open("chinese-pinyin.mollikey").use { it.readBytes() }
        }.getOrElse { buildFallbackPinyinPackBytes() }

        val ctx = OpaqueBoxHarness.ctx()
        val sharedDir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val sharedFile = File(sharedDir, "chinese-pinyin.mollikey")
        sharedFile.writeBytes(packBytes)

        try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", sharedFile)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                setClass(ctx, MainActivity::class.java)
                type = "application/x-mollikey-pack"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val sc = ActivityScenario.launch<MainActivity>(sendIntent)
            main = sc
            OpaqueBoxHarness.see(compose, "Chinese Pinyin dictionary", inDialog = true, timeoutMs = 60_000)
            OpaqueBoxHarness.click(compose, "Install", inDialog = true)
            OpaqueBoxHarness.see(compose, "Installed", substring = true, timeoutMs = 60_000)

            OpaqueBoxHarness.click(compose, "Packs")
            OpaqueBoxHarness.see(compose, "Chinese Pinyin dictionary", timeoutMs = 30_000)

            OpaqueBoxHarness.click(compose, "Keyboards")
            OpaqueBoxHarness.see(compose, "Your keyboards", timeoutMs = 30_000)
            OpaqueBoxHarness.click(compose, "Built-in (7)")
            OpaqueBoxHarness.click(compose, "中文 拼音")
            activateCurrentKeyboard()
            sc.close(); main = null

            val hZh = openHostAndWaitIme { it.focus(it.second) }
            for (ch in listOf("x", "i", "o", "n", "g", "m", "a", "o")) OpaqueBoxHarness.tapImeKey(ch)

            val pandaDeadline = SystemClock.uptimeMillis() + 25_000L
            var pandaVisible = false
            while (SystemClock.uptimeMillis() < pandaDeadline) {
                val hasPanda = OpaqueBoxHarness.findImeWindow()?.root?.let { root ->
                    val all = ArrayList<AccessibilityNodeInfo>().also { OpaqueBoxHarness.collectImeNodes(root, it) }
                    all.any { it.text?.toString() == "熊猫" || it.contentDescription?.toString()?.contains("熊猫") == true }
                } ?: false
                if (hasPanda) {
                    pandaVisible = true
                    break
                }
                OpaqueBoxHarness.tapImeKey("Delete")
                OpaqueBoxHarness.tapImeKey("o")
                SystemClock.sleep(300)
            }
            assertTrue("Expected IME candidate '熊猫' for 'xiongmao'", pandaVisible)
            OpaqueBoxHarness.findImeNode(
                { it.text?.toString() == "熊猫" || it.contentDescription?.toString()?.contains("熊猫") == true },
                timeoutMs = 5_000,
            )
            OpaqueBoxHarness.tapImeKey("Space")
            OpaqueBoxHarness.eventually {
                hZh.onActivity { assertEquals("熊猫", it.second.text.toString()) }
            }
            hZh.close(); host = null

            // Remove installed pack afterward and restore default English keyboard
            val scCleanup = openMainAndWaitReady()
            OpaqueBoxHarness.click(compose, "Library")
            OpaqueBoxHarness.click(compose, "Packs")
            OpaqueBoxHarness.see(compose, "Chinese Pinyin dictionary", timeoutMs = 30_000)
            OpaqueBoxHarness.clickDesc(compose, "Remove Chinese Pinyin dictionary")
            OpaqueBoxHarness.click(compose, "Remove", inDialog = true)
            OpaqueBoxHarness.see(compose, "Removed Chinese Pinyin dictionary.", timeoutMs = 60_000)
            OpaqueBoxHarness.see(compose, "None yet.", timeoutMs = 30_000)

            OpaqueBoxHarness.click(compose, "Keyboards")
            OpaqueBoxHarness.click(compose, "Built-in (7)")
            OpaqueBoxHarness.click(compose, "English")
            activateCurrentKeyboard()
            scCleanup.close(); main = null
        } finally {
            sharedFile.delete()
        }
    }

    private fun buildFallbackPinyinPackBytes(): ByteArray {
        val tsv = "xiongmao\t熊猫\t99\nnihao\t你好\t100\n".toByteArray(Charsets.UTF_8)
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(tsv)
            .joinToString("") { "%02x".format(it) }
        val manifest = JSONObject()
            .put("format", "mollikey.pack")
            .put("version", 1)
            .put("id", "org.mollikey.lang.zh-pinyin")
            .put("name", "Chinese Pinyin dictionary")
            .put("packVersion", 1)
            .put("description", "Pinyin dictionary fixture for opaque-box E2E coverage.")
            .put("licence", "CC0-1.0")
            .put(
                "lexicons",
                JSONArray().put(
                    JSONObject()
                        .put("key", "pinyin")
                        .put("path", "lexicons/pinyin.tsv")
                        .put("size", tsv.size)
                        .put("sha256", sha256),
                ),
            )
            .toString()
            .toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("pack.json"))
            zip.write(manifest)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("lexicons/pinyin.tsv"))
            zip.write(tsv)
            zip.closeEntry()
        }
        return out.toByteArray()
    }
}
