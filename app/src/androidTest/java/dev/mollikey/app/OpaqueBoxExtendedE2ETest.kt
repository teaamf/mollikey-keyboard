package dev.mollikey.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.IdlingPolicies
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Extended pure opaque-box E2E suite covering Tier 5 gaps:
 * `D41` `GroupVariant` live IME typing & isolation (`T5-05`),
 * negative/downgrade/ZIP-bomb `.mollikey` pack rejection (`T5-06`),
 * `RULES` (`runes-example.mollikey`) + Pinyin partial retention + Romaji `nn`/`kitte` + Hangul split (`T5-07`),
 * `WordEngine` `SymSpell` (`>1,100` words) + opt-in learning + `ToolsPanel`/`Typing help` + batch colour (`T5-04`/`T5-08`/`T5-10`).
 *
 * Strictly zero imports from `dev.mollikey.core.*`, `Repository`, `TestHooks`, `MolliKeyImeService`, or `KeyboardView`.
 */
@RunWith(AndroidJUnit4::class)
class OpaqueBoxExtendedE2ETest {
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
        main?.close(); main = null
        host?.close(); host = null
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

    private fun launchPackSend(filename: String, bytes: ByteArray): Pair<ActivityScenario<MainActivity>, File> {
        val ctx = OpaqueBoxHarness.ctx()
        val sharedDir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val sharedFile = File(sharedDir, filename)
        sharedFile.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", sharedFile)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            setClass(ctx, MainActivity::class.java)
            type = "application/x-mollikey-pack"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val sc = ActivityScenario.launch<MainActivity>(sendIntent)
        main = sc
        return sc to sharedFile
    }

    private fun imeNodesNow(): List<AccessibilityNodeInfo> =
        OpaqueBoxHarness.findImeWindow()?.root?.let { r ->
            ArrayList<AccessibilityNodeInfo>().also { OpaqueBoxHarness.collectImeNodes(r, it) }
        }.orEmpty()

    private fun tapImeChip(label: String, timeoutMs: Long = 10_000) {
        val node = OpaqueBoxHarness.findImeNode(
            { it.text?.toString() == label || it.contentDescription?.toString()?.contains(label) == true },
            timeoutMs,
        )
        val b = OpaqueBoxHarness.imeBounds(node)
        OpaqueBoxHarness.injectTap(b.exactCenterX(), b.exactCenterY())
    }

    private fun removePackFromLibrary(packName: String) {
        val sc = openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Library")
        OpaqueBoxHarness.click(compose, "Packs")
        OpaqueBoxHarness.see(compose, packName, timeoutMs = 30_000)
        OpaqueBoxHarness.clickDesc(compose, "Remove $packName")
        OpaqueBoxHarness.click(compose, "Remove", inDialog = true)
        OpaqueBoxHarness.see(compose, "Removed $packName.", timeoutMs = 60_000)
        sc.close(); main = null
    }

    /**
     * `T5-05` (`D41` `GroupVariant` End-to-End Live IME):
     * Creates `"My Spanish"` from `"Latin letters"`, adds a `Long-press -> ñ` override on `n` and replaces `q` with `k`,
     * wires it via `"Add to keyboard"` -> `"New keyboard"` (`"Spanish Pad"`) -> `"Use this keyboard"`, verifies sole-group
     * delete refusal, types `ñ` and replacement `k` in `TestHostActivity`, then switches to `"English"` and confirms
     * base `Latin letters` keeps `q` and does NOT type `ñ` on `n` long-press.
     */
    @Test
    fun opaqueBox_t5_05_d41GroupVariantLiveImeIsolationAndSoleGroupDeleteRefusal() {
        requireDisposableDevice()
        OpaqueBoxHarness.ensureMolliKeySelected()

        openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Built-in (7)")
        OpaqueBoxHarness.click(compose, "English")
        OpaqueBoxHarness.click(compose, "Latin letters")
        OpaqueBoxHarness.clickDesc(compose, "Group options")
        OpaqueBoxHarness.click(compose, "Create language version")
        OpaqueBoxHarness.replaceLabeledField(compose, "Name", "My Spanish", inDialog = true)
        OpaqueBoxHarness.click(compose, "OK", inDialog = true)

        OpaqueBoxHarness.see(compose, "My Spanish")
        OpaqueBoxHarness.see(compose, "Based on Latin letters")

        // Override n -> Long-press types 'ñ'
        OpaqueBoxHarness.click(compose, "Add key override")
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("n"))
        OpaqueBoxHarness.click(compose, "n", inDialog = true)
        OpaqueBoxHarness.click(compose, "Override a gesture", inDialog = true)
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Long-press"))
        OpaqueBoxHarness.click(compose, "Long-press", inDialog = true)
        OpaqueBoxHarness.see(compose, "Long-press does…", inDialog = true)
        OpaqueBoxHarness.replaceLabeledField(compose, "Text", "ñ", inDialog = true)
        OpaqueBoxHarness.click(compose, "Save", inDialog = true)
        OpaqueBoxHarness.see(compose, "Long-press: Types “ñ”")

        // Replace q with k
        OpaqueBoxHarness.click(compose, "Add key override")
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("q"))
        OpaqueBoxHarness.click(compose, "q", inDialog = true)
        OpaqueBoxHarness.click(compose, "Replace with another key", inDialog = true)
        OpaqueBoxHarness.replaceLabeledField(compose, "Find", "k", inDialog = true)
        OpaqueBoxHarness.clickDesc(compose, "Built-in examples", substring = true, inDialog = true)
        val pickK = (hasText("k") or hasAnyDescendant(hasText("k"))) and
            hasClickAction() and isEnabled() and !hasSetTextAction() and hasAnyAncestor(isDialog())
        compose.onAllNodes(pickK).onFirst().performScrollTo().performClick()
        compose.waitForIdle()
        OpaqueBoxHarness.see(compose, "Replaced by k")

        // Add to keyboard -> New keyboard "Spanish Pad" -> Use this keyboard
        OpaqueBoxHarness.clickDesc(compose, "Group options")
        OpaqueBoxHarness.click(compose, "Add to keyboard")
        OpaqueBoxHarness.click(compose, "New keyboard", inDialog = true)
        OpaqueBoxHarness.replaceLabeledField(compose, "Name", "Spanish Pad", inDialog = true)
        OpaqueBoxHarness.click(compose, "OK", inDialog = true)
        OpaqueBoxHarness.see(compose, "Spanish Pad")
        activateCurrentKeyboard()

        // Verify sole-group variant delete refusal
        OpaqueBoxHarness.click(compose, "My Spanish")
        OpaqueBoxHarness.clickDesc(compose, "Group options")
        OpaqueBoxHarness.click(compose, "Delete")
        OpaqueBoxHarness.click(compose, "Delete", inDialog = true)
        OpaqueBoxHarness.see(compose, "only group", substring = true)
        main?.close(); main = null

        // Live IME typing on Spanish Pad
        val h1 = openHostAndWaitIme { it.focus(it.second) }
        OpaqueBoxHarness.findImeKeyByLabel("n")
        assertTrue(
            "Replaced 'q' must not appear on Spanish Pad",
            imeNodesNow().none { it.contentDescription?.toString() == "q" },
        )
        OpaqueBoxHarness.holdImeKey("n", holdMs = 800)
        OpaqueBoxHarness.tapImeKey("k")
        OpaqueBoxHarness.eventually {
            h1.onActivity { assertEquals("ñk", it.second.text.toString()) }
        }
        h1.close(); host = null

        // Switch back to English and confirm base Latin letters is isolated
        openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Built-in (7)")
        OpaqueBoxHarness.click(compose, "English")
        activateCurrentKeyboard()
        main?.close(); main = null

        val h2 = openHostAndWaitIme { it.focus(it.second) }
        OpaqueBoxHarness.findImeKeyByLabel("q")
        OpaqueBoxHarness.holdImeKey("n", holdMs = 800)
        SystemClock.sleep(250)
        h2.onActivity {
            assertFalse("Base English 'n' long-press must not type ñ", "ñ" in it.second.text.toString())
        }
    }

    /**
     * `T5-06` (Negative `.mollikey` Pack Rejection via `ACTION_SEND` & `"Open a pack"`):
     * (a) non-PK bytes -> `"Could not open that file."` & packs unchanged;
     * (b) tampered SHA-256 -> `"Not a pack MolliKey can use"`;
     * (c) ZIP bomb expanding >96 MB -> rejected cleanly;
     * (d) install valid `v2` then send `v1` -> `"Not installed"` / `"newer version"` & `v2` stays active;
     * (e) `"Open a pack"` via `ACTION_OPEN_DOCUMENT` stub rejects invalid pack cleanly.
     */
    @Test
    fun opaqueBox_t5_06_invalidAndDowngradePackRejectionViaActionSendAndOpenPack() {
        requireDisposableDevice()

        // (a) Non-PK bytes
        val (scNonPk, nonPkFile) = launchPackSend("bad-non-pk.mollikey", "NOT_A_ZIP_PACK".toByteArray(Charsets.UTF_8))
        try {
            OpaqueBoxHarness.see(compose, "Could not open that file.", timeoutMs = 45_000)
            OpaqueBoxHarness.click(compose, "Library")
            OpaqueBoxHarness.click(compose, "Packs")
            OpaqueBoxHarness.see(compose, "None yet.", substring = true, timeoutMs = 20_000)
        } finally {
            scNonPk.close(); main = null
            nonPkFile.delete()
        }

        // (b) Tampered SHA-256
        val tamperedBytes = buildTestPackBytes(
            id = "org.mollikey.test.tampered",
            name = "Tampered Pack",
            packVersion = 1,
            words = mapOf("en" to "alpha\t10\n"),
            tamperSha256 = true,
        )
        val (scTampered, tamperedFile) = launchPackSend("tampered.mollikey", tamperedBytes)
        try {
            OpaqueBoxHarness.see(compose, "Not a pack MolliKey can use", substring = true, timeoutMs = 45_000)
            OpaqueBoxHarness.see(compose, "missing or damaged", substring = true)
            OpaqueBoxHarness.click(compose, "Library")
            OpaqueBoxHarness.click(compose, "Packs")
            OpaqueBoxHarness.see(compose, "None yet.", substring = true)
        } finally {
            scTampered.close(); main = null
            tamperedFile.delete()
        }

        // (c) ZIP bomb expanding >96 MB
        val bombBytes = buildZipBombPackBytes()
        val (scBomb, bombFile) = launchPackSend("zip-bomb.mollikey", bombBytes)
        try {
            OpaqueBoxHarness.see(compose, "Not a pack MolliKey can use", substring = true, timeoutMs = 60_000)
            OpaqueBoxHarness.see(compose, "expands to more than", substring = true)
        } finally {
            scBomb.close(); main = null
            bombFile.delete()
        }

        // (d) Install v2 then reject downgrade v1
        val v2Bytes = buildTestPackBytes(
            id = "org.mollikey.test.neg",
            name = "Test Neg Pack",
            packVersion = 2,
            words = mapOf("en" to "negwordtwo\t10\n"),
        )
        val (scV2, v2File) = launchPackSend("neg-v2.mollikey", v2Bytes)
        try {
            OpaqueBoxHarness.see(compose, "Test Neg Pack · v2", inDialog = true, timeoutMs = 45_000)
            OpaqueBoxHarness.click(compose, "Install", inDialog = true)
            OpaqueBoxHarness.see(compose, "Installed Test Neg Pack", substring = true, timeoutMs = 45_000)
        } finally {
            scV2.close(); main = null
            v2File.delete()
        }

        val v1Bytes = buildTestPackBytes(
            id = "org.mollikey.test.neg",
            name = "Test Neg Pack",
            packVersion = 1,
            words = mapOf("en" to "negwordone\t10\n"),
        )
        val (scV1, v1File) = launchPackSend("neg-v1.mollikey", v1Bytes)
        try {
            OpaqueBoxHarness.see(compose, "Test Neg Pack · v1", inDialog = true, timeoutMs = 45_000)
            OpaqueBoxHarness.click(compose, "Install", inDialog = true)
            OpaqueBoxHarness.see(compose, "Not installed", substring = true, timeoutMs = 45_000)
            OpaqueBoxHarness.see(compose, "newer version", substring = true)
            OpaqueBoxHarness.click(compose, "Library")
            OpaqueBoxHarness.click(compose, "Packs")
            OpaqueBoxHarness.see(compose, "v2 ·", substring = true)
        } finally {
            scV1.close(); main = null
            v1File.delete()
        }

        // (e) "Open a pack" via ACTION_OPEN_DOCUMENT stub rejects tampered pack, then remove v2
        val ctx = OpaqueBoxHarness.ctx()
        val sharedDir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val docFile = File(sharedDir, "open-tampered.mollikey").apply { writeBytes(tamperedBytes) }
        try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", docFile)
            val scOpen = openMainAndWaitReady()
            OpaqueBoxHarness.click(compose, "Library")
            OpaqueBoxHarness.click(compose, "Packs")
            OpaqueBoxHarness.see(compose, "Test Neg Pack", timeoutMs = 20_000)
            Intents.init()
            try {
                Intents.intending(hasAction(Intent.ACTION_OPEN_DOCUMENT))
                    .respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri)))
                OpaqueBoxHarness.click(compose, "Open a pack")
                OpaqueBoxHarness.see(compose, "Not a pack MolliKey can use", substring = true, timeoutMs = 30_000)
            } finally {
                Intents.release()
            }
            OpaqueBoxHarness.clickDesc(compose, "Remove Test Neg Pack")
            OpaqueBoxHarness.click(compose, "Remove", inDialog = true)
            OpaqueBoxHarness.see(compose, "None yet.", substring = true, timeoutMs = 30_000)
            scOpen.close(); main = null
        } finally {
            docFile.delete()
        }
    }

    /**
     * `T5-07` (`RULES` `runes-example.mollikey`, Pinyin partial-syllable retention, Romaji `nn`/`kitte`, Hangul split):
     * - Installs `runes-example.mollikey` -> types `thing` -> commits `"ᚦᛁᛜ"` -> removes pack;
     * - Installs `chinese-pinyin.mollikey` -> types `nihaoma` -> taps `"你好"` -> verifies `"ma"` stays composing (`"吗"`)
     *   -> taps `"吗"` -> asserts `"你好吗"` -> removes pack;
     * - `日本語 ローマ字`: `kittenna` + `Space` -> `"きってんな"`;
     * - `한국어`: `ㅎㅏㄴㄱㅡㄹㅇㅏ` -> `"한글아"`.
     */
    @Test
    fun opaqueBox_t5_07_rulesRunesPinyinPartialRetentionRomajiAndHangulSplit() {
        requireDisposableDevice()
        OpaqueBoxHarness.ensureMolliKeySelected()

        // Part A: RULES (runes-example.mollikey)
        val runesBytes = runCatching {
            OpaqueBoxHarness.inst().context.assets.open("runes-example.mollikey").use { it.readBytes() }
        }.getOrElse { buildFallbackRunesPackBytes() }
        val (scRunes, runesFile) = launchPackSend("runes-example.mollikey", runesBytes)
        try {
            OpaqueBoxHarness.see(compose, "Runes (example)", inDialog = true, timeoutMs = 45_000)
            OpaqueBoxHarness.click(compose, "Install", inDialog = true)
            OpaqueBoxHarness.see(compose, "Installed Runes (example)", substring = true, timeoutMs = 45_000)
            OpaqueBoxHarness.click(compose, "Keyboards")
            OpaqueBoxHarness.click(compose, "Runes")
            activateCurrentKeyboard()
            scRunes.close(); main = null

            val hRunes = openHostAndWaitIme { it.focus(it.second) }
            for (ch in listOf("t", "h", "i", "n", "g")) OpaqueBoxHarness.tapImeKey(ch)
            OpaqueBoxHarness.findImeNode(
                { it.text?.toString() == "ᚦᛁᛜ" || it.contentDescription?.toString()?.contains("ᚦᛁᛜ") == true },
                timeoutMs = 10_000,
            )
            OpaqueBoxHarness.tapImeKey("Space")
            OpaqueBoxHarness.eventually {
                hRunes.onActivity { assertEquals("ᚦᛁᛜ ", it.second.text.toString()) }
            }
            hRunes.close(); host = null
            removePackFromLibrary("Runes (example)")
        } finally {
            runesFile.delete()
        }

        // Part B: Pinyin partial-syllable retention (nihaoma -> tap 你好 -> ma remains composing -> tap 吗 -> 你好吗)
        val pinyinBytes = runCatching {
            OpaqueBoxHarness.inst().context.assets.open("chinese-pinyin.mollikey").use { it.readBytes() }
        }.getOrElse { buildFallbackPinyinPackBytes() }
        val (scPinyin, pinyinFile) = launchPackSend("chinese-pinyin.mollikey", pinyinBytes)
        try {
            OpaqueBoxHarness.see(compose, "Chinese Pinyin dictionary", inDialog = true, timeoutMs = 45_000)
            OpaqueBoxHarness.click(compose, "Install", inDialog = true)
            OpaqueBoxHarness.see(compose, "Installed Chinese Pinyin dictionary", substring = true, timeoutMs = 45_000)
            OpaqueBoxHarness.click(compose, "Keyboards")
            OpaqueBoxHarness.click(compose, "Built-in (7)")
            OpaqueBoxHarness.click(compose, "中文 拼音")
            activateCurrentKeyboard()
            scPinyin.close(); main = null

            val hZh = openHostAndWaitIme { it.focus(it.second) }
            for (ch in listOf("n", "i", "h", "a", "o", "m", "a")) OpaqueBoxHarness.tapImeKey(ch)
            tapImeChip("你好", timeoutMs = 10_000)
            // Unconsumed "ma" must stay composing and offer "吗"
            tapImeChip("吗", timeoutMs = 10_000)
            OpaqueBoxHarness.eventually {
                hZh.onActivity { assertEquals("你好吗", it.second.text.toString()) }
            }
            hZh.close(); host = null
            removePackFromLibrary("Chinese Pinyin dictionary")
        } finally {
            pinyinFile.delete()
        }

        // Part C: Romaji kitte + nn -> きってんな
        val scJa = openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Built-in (7)")
        OpaqueBoxHarness.click(compose, "日本語 ローマ字")
        activateCurrentKeyboard()
        scJa.close(); main = null

        val hJa = openHostAndWaitIme { it.focus(it.second) }
        for (ch in listOf("k", "i", "t", "t", "e", "n", "n", "n", "a")) OpaqueBoxHarness.tapImeKey(ch)
        OpaqueBoxHarness.tapImeKey("Space")
        OpaqueBoxHarness.eventually {
            hJa.onActivity { assertEquals("きってんな", it.second.text.toString()) }
        }
        hJa.close(); host = null

        // Part D: Hangul final-consonant split ㅎㅏㄴㄱㅡㄹㅇㅏ -> 한글아
        val scKo = openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Built-in (7)")
        OpaqueBoxHarness.click(compose, "한국어")
        activateCurrentKeyboard()
        scKo.close(); main = null

        val hKo = openHostAndWaitIme { it.focus(it.second) }
        for (j in listOf("ㅎ", "ㅏ", "ㄴ", "ㄱ", "ㅡ", "ㄹ", "ㅇ", "ㅏ")) OpaqueBoxHarness.tapImeKey(j)
        OpaqueBoxHarness.eventually {
            hKo.onActivity { assertEquals("한글아", it.second.text.toString()) }
        }
        hKo.close(); host = null

        // Restore default English
        val scEn = openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Built-in (7)")
        OpaqueBoxHarness.click(compose, "English")
        activateCurrentKeyboard()
        scEn.close(); main = null
    }

    /**
     * `T5-04`, `T5-08`, `T5-10`:
     * - Installs synthetic `>1,100`-word pack (`SymSpell` threshold) with `"waiting\t5000"` -> types `"waitting"`
     *   -> taps `"waiting"` suggestion -> removes pack;
     * - Enables `"Learn from my typing"` -> types `"mollizephyr "` -> `hideSoftInput` -> re-opens -> types `"mollize"`
     *   -> asserts `"mollizephyr"` suggested -> verifies `IME_FLAG_NO_PERSONALIZED_LEARNING` never learns -> `"Erase"`;
     * - Verifies `"Android personal words: local matching"` disclosure in `Phone services` and `"Row select"` /
     *   `"Change key colour"` / `"Reset key colour"` on `"Latin letters"`;
     * - Verifies `"More"` -> `ToolsPanel` toggle + `"Typing help"` capitals recovery.
     */
    @Test
    fun opaqueBox_t5_04_t5_08_t5_10_symSpellOptInLearningToolsPanelTypingHelpAndBatchColour() {
        requireDisposableDevice()
        OpaqueBoxHarness.ensureMolliKeySelected()

        // Part A: SymSpell (>1,100 words) pack
        val wordList = buildString {
            append("waiting\t5000\n")
            for (i in 1..1150) {
                append("symword").append(i.toString().padStart(4, '0')).append("\t10\n")
            }
        }
        val symPack = buildTestPackBytes(
            id = "org.mollikey.test.symspell",
            name = "SymSpell Test Pack",
            packVersion = 1,
            words = mapOf("en" to wordList),
        )
        val (scSym, symFile) = launchPackSend("symspell.mollikey", symPack)
        try {
            OpaqueBoxHarness.see(compose, "SymSpell Test Pack · v1", inDialog = true, timeoutMs = 45_000)
            OpaqueBoxHarness.click(compose, "Install", inDialog = true)
            OpaqueBoxHarness.see(compose, "Installed SymSpell Test Pack", substring = true, timeoutMs = 45_000)
            scSym.close(); main = null

            val hSym = openHostAndWaitIme { it.focus(it.second) }
            for (ch in listOf("w", "a", "i", "t", "t", "i", "n", "g")) OpaqueBoxHarness.tapImeKey(ch)
            tapImeChip("waiting", timeoutMs = 15_000)
            OpaqueBoxHarness.eventually {
                hSym.onActivity { assertEquals("waiting ", it.second.text.toString()) }
            }
            hSym.close(); host = null
            removePackFromLibrary("SymSpell Test Pack")
        } finally {
            symFile.delete()
        }

        // Part B: Opt-in Learn from my typing + hideSoftInput flush + NO_PERSONALIZED_LEARNING + Erase
        val scLearn = openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Library")
        OpaqueBoxHarness.click(compose, "Words")
        OpaqueBoxHarness.see(compose, "Learn from my typing")
        val learnToggle = compose.onAllNodes(hasContentDescription("Learn from my typing") and isToggleable()).onFirst()
        if (runCatching { learnToggle.assertIsOff() }.isSuccess) {
            learnToggle.performScrollTo().performClick()
            compose.waitForIdle()
        }
        learnToggle.assertIsOn()
        scLearn.close(); main = null

        val hLearn = openHostAndWaitIme { it.focus(it.second) }
        for (ch in listOf("m", "o", "l", "l", "i", "z", "e", "p", "h", "y", "r")) OpaqueBoxHarness.tapImeKey(ch)
        OpaqueBoxHarness.tapImeKey("Space")
        hLearn.onActivity {
            OpaqueBoxHarness.ctx().getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(it.second.windowToken, 0)
        }
        OpaqueBoxHarness.waitImeGoneOrChanged(6_000) { it.isEmpty() }

        hLearn.onActivity {
            it.second.setText("")
            it.focus(it.second)
        }
        OpaqueBoxHarness.waitImeSettled(10_000)
        for (ch in listOf("m", "o", "l", "l", "i", "z", "e")) OpaqueBoxHarness.tapImeKey(ch)
        OpaqueBoxHarness.findImeNode(
            { it.text?.toString() == "mollizephyr" || it.contentDescription?.toString()?.contains("mollizephyr") == true },
            timeoutMs = 15_000,
        )

        // Verify IME_FLAG_NO_PERSONALIZED_LEARNING never learns
        hLearn.onActivity {
            it.second.setText("")
            it.second.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            it.focus(it.second)
            OpaqueBoxHarness.ctx().getSystemService(InputMethodManager::class.java).restartInput(it.second)
        }
        OpaqueBoxHarness.waitImeSettled(8_000)
        for (ch in listOf("m", "o", "l", "l", "i", "n", "o", "z", "a", "p")) OpaqueBoxHarness.tapImeKey(ch)
        OpaqueBoxHarness.tapImeKey("Space")
        hLearn.onActivity {
            OpaqueBoxHarness.ctx().getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(it.second.windowToken, 0)
        }
        OpaqueBoxHarness.waitImeGoneOrChanged(6_000) { it.isEmpty() }

        hLearn.onActivity {
            it.second.setText("")
            it.second.imeOptions = 0
            it.focus(it.second)
            OpaqueBoxHarness.ctx().getSystemService(InputMethodManager::class.java).restartInput(it.second)
        }
        OpaqueBoxHarness.waitImeSettled(8_000)
        for (ch in listOf("m", "o", "l", "l", "i", "n", "o", "z")) OpaqueBoxHarness.tapImeKey(ch)
        SystemClock.sleep(800)
        assertFalse(
            "IME_FLAG_NO_PERSONALIZED_LEARNING field must never learn words",
            imeNodesNow().any { it.text?.toString() == "mollinozap" || it.contentDescription?.toString()?.contains("mollinozap") == true },
        )
        hLearn.close(); host = null

        // Erase learned words & disable learning, plus Part C: Phone services & batch colour
        val scUi = openMainAndWaitReady()
        OpaqueBoxHarness.click(compose, "Library")
        OpaqueBoxHarness.click(compose, "Words")
        OpaqueBoxHarness.click(compose, "Erase")
        OpaqueBoxHarness.click(compose, "Erase", inDialog = true)
        OpaqueBoxHarness.see(compose, "Erased what was learned.", timeoutMs = 20_000)
        val learnToggleOff = compose.onAllNodes(hasContentDescription("Learn from my typing") and isToggleable()).onFirst()
        learnToggleOff.performScrollTo().performClick()
        compose.waitForIdle()
        learnToggleOff.assertIsOff()

        // Phone services: Android personal words disclosure & check
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)
        OpaqueBoxHarness.click(compose, "Keyboards")
        OpaqueBoxHarness.click(compose, "Phone services")
        OpaqueBoxHarness.see(compose, "Android personal words: local matching")
        OpaqueBoxHarness.click(compose, "Android personal words: local matching")
        OpaqueBoxHarness.see(compose, "Keeps nothing")
        OpaqueBoxHarness.click(compose, "Check access for phone language")
        OpaqueBoxHarness.click(compose, "MolliKey: words")

        // Row select -> Change key colour -> Reset key colour on Latin letters
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)
        OpaqueBoxHarness.click(compose, "Library")
        OpaqueBoxHarness.click(compose, "Groups")
        OpaqueBoxHarness.clickDesc(compose, "Built-in examples", substring = true)
        OpaqueBoxHarness.click(compose, "Latin letters")
        OpaqueBoxHarness.clickDesc(compose, "Group options")
        OpaqueBoxHarness.click(compose, "Select keys")
        OpaqueBoxHarness.click(compose, "Row select")
        OpaqueBoxHarness.click(compose, "Change key colour")
        OpaqueBoxHarness.clickDesc(compose, "Key colour: Blue", inDialog = true)
        OpaqueBoxHarness.see(compose, "Colour saved for selected keys.")
        OpaqueBoxHarness.clickDesc(compose, "Group options")
        OpaqueBoxHarness.click(compose, "Select keys")
        OpaqueBoxHarness.click(compose, "Row select")
        OpaqueBoxHarness.click(compose, "Reset key colour")
        OpaqueBoxHarness.see(compose, "Reset colour for selected keys.")
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)
        OpaqueBoxHarness.click(compose, "Keyboards")
        OpaqueBoxHarness.click(compose, "Built-in (7)")
        OpaqueBoxHarness.click(compose, "Français")
        activateCurrentKeyboard()
        OpaqueBoxHarness.clickDesc(compose, "Back to", substring = true)
        OpaqueBoxHarness.click(compose, "Built-in (7)")
        OpaqueBoxHarness.click(compose, "English")
        activateCurrentKeyboard()
        scUi.close(); main = null

        // Part D: Opaque-box More -> ToolsPanel toggle + Typing help capitals recovery
        val hTools = openHostAndWaitIme {
            it.second.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            it.second.setText("")
            it.focus(it.second)
        }
        tapImeChip("More", timeoutMs = 6_000)
        val editToolsBtn = OpaqueBoxHarness.findImeNode(
            { it.contentDescription?.toString() == "Choose the bar's tools" },
            timeoutMs = 6_000,
        )
        val editBounds = OpaqueBoxHarness.imeBounds(editToolsBtn)
        OpaqueBoxHarness.injectTap(editBounds.exactCenterX(), editBounds.exactCenterY())
        tapImeChip("Select all, not in the bar", timeoutMs = 6_000)
        OpaqueBoxHarness.findImeNode(
            { it.contentDescription?.toString() == "Select all, in the bar" && it.isEnabled },
            timeoutMs = 10_000,
        )
        tapImeChip("Select all, in the bar", timeoutMs = 6_000)
        OpaqueBoxHarness.findImeNode(
            { it.contentDescription?.toString() == "Select all, not in the bar" && it.isEnabled },
            timeoutMs = 10_000,
        )
        val helpBtn = OpaqueBoxHarness.findImeNode(
            { it.contentDescription?.toString() == "Typing help" },
            timeoutMs = 6_000,
        )
        val helpBounds = OpaqueBoxHarness.imeBounds(helpBtn)
        OpaqueBoxHarness.injectTap(helpBounds.exactCenterX(), helpBounds.exactCenterY())
        tapImeChip("Undo Capitals at sentence start", timeoutMs = 6_000)
        // Tapping "Undo Capitals at sentence start" calls closeToolsPanel() directly (MolliKeyImeService.kt:606).
        OpaqueBoxHarness.findImeKeyByLabel("a", timeoutMs = 10_000)
        hTools.close(); host = null
    }

    private fun buildTestPackBytes(
        id: String,
        name: String,
        packVersion: Int,
        words: Map<String, String> = emptyMap(),
        tamperSha256: Boolean = false,
    ): ByteArray {
        val wordEntries = words.map { (lang, content) ->
            val bytes = content.toByteArray(Charsets.UTF_8)
            val sha = if (tamperSha256) "0".repeat(64) else sha256Hex(bytes)
            Triple(lang, "words/$lang.txt", bytes) to JSONObject()
                .put("key", lang)
                .put("path", "words/$lang.txt")
                .put("size", bytes.size)
                .put("sha256", sha)
        }
        val manifest = JSONObject()
            .put("format", "mollikey.pack")
            .put("version", 1)
            .put("id", id)
            .put("name", name)
            .put("packVersion", packVersion)
            .put("description", "Synthetic test pack.")
            .put("licence", "CC0-1.0")
            .put("words", JSONArray().apply { wordEntries.forEach { put(it.second) } })
            .toString()
            .toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("pack.json"))
            zip.write(manifest)
            zip.closeEntry()
            wordEntries.forEach { (fileInfo, _) ->
                zip.putNextEntry(ZipEntry(fileInfo.second))
                zip.write(fileInfo.third)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun buildZipBombPackBytes(): ByteArray {
        val manifest = JSONObject()
            .put("format", "mollikey.pack")
            .put("version", 1)
            .put("id", "org.mollikey.test.bomb")
            .put("name", "Bomb Pack")
            .put("packVersion", 1)
            .put("licence", "CC0-1.0")
            .toString()
            .toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("pack.json"))
            zip.write(manifest)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("words/en.txt"))
            val chunk = ByteArray(1024 * 1024) { 'a'.code.toByte() }
            repeat(97) { zip.write(chunk) }
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun buildFallbackPinyinPackBytes(): ByteArray {
        val tsv = "xiongmao\t熊猫\t99\nnihao\t你好\t100\nma\t吗\t90\n".toByteArray(Charsets.UTF_8)
        val sha256 = sha256Hex(tsv)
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

    private fun buildFallbackRunesPackBytes(): ByteArray {
        val rules = listOf(
            "th" to "ᚦ", "ng" to "ᛜ", "ei" to "ᛇ", "f" to "ᚠ", "u" to "ᚢ", "a" to "ᚨ", "r" to "ᚱ",
            "k" to "ᚲ", "c" to "ᚲ", "q" to "ᚲ", "g" to "ᚷ", "w" to "ᚹ", "v" to "ᚹ", "h" to "ᚺ",
            "n" to "ᚾ", "i" to "ᛁ", "y" to "ᛁ", "j" to "ᛃ", "p" to "ᛈ", "z" to "ᛉ", "s" to "ᛊ",
            "t" to "ᛏ", "b" to "ᛒ", "e" to "ᛖ", "m" to "ᛗ", "l" to "ᛚ", "o" to "ᛟ", "d" to "ᛞ",
            "x" to "ᚲᛊ",
        )
        val cfg = JSONObject()
            .put("schemaVersion", 3)
            .put("builtInVersion", 0)
            .put(
                "writingSystems",
                JSONArray().put(
                    JSONObject()
                        .put("id", "runic")
                        .put("script", "Runr")
                        .put("textDirection", "LTR")
                        .put("name", "Runic"),
                ),
            )
            .put(
                "languageProfiles",
                JSONArray().put(
                    JSONObject()
                        .put("id", "runes")
                        .put("language", "x-runes")
                        .put("writingSystemIds", JSONArray().put("runic"))
                        .put("inputMethod", "RULES")
                        .put("name", "Runes")
                        .put(
                            "rules",
                            JSONArray().apply {
                                rules.forEach { (f, t) -> put(JSONObject().put("from", f).put("to", t)) }
                            },
                        ),
                ),
            )
            .put(
                "keyboards",
                JSONArray().put(
                    JSONObject()
                        .put("id", "runes")
                        .put("name", "Runes")
                        .put("groupIds", JSONArray().put("latin").put("symbols"))
                        .put("stateIds", JSONArray().put("case").put("caps-lock"))
                        .put("languageProfileId", "runes")
                        .put("feedbackProfileId", "standard")
                        .put("themeId", "dark")
                        .put("toolbarGroupId", "toolbar"),
                ),
            )
            .toString()
            .toByteArray(Charsets.UTF_8)
        val words = "ᚠᚢᚦᚨᚱᚲ\t10\nᚱᚢᚾᚨ\t8\nᛁᛖᛊ\t5\n".toByteArray(Charsets.UTF_8)
        val manifest = JSONObject()
            .put("format", "mollikey.pack")
            .put("version", 1)
            .put("id", "org.mollikey.example.runes")
            .put("name", "Runes (example)")
            .put("packVersion", 1)
            .put("description", "Fallback runes pack for opaque-box E2E coverage.")
            .put("licence", "CC0-1.0")
            .put(
                "words",
                JSONArray().put(
                    JSONObject()
                        .put("key", "x-runes")
                        .put("path", "words/x-runes.txt")
                        .put("size", words.size)
                        .put("sha256", sha256Hex(words)),
                ),
            )
            .toString()
            .toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("pack.json"))
            zip.write(manifest)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("configuration.json"))
            zip.write(cfg)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("words/x-runes.txt"))
            zip.write(words)
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
