package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Test

class ResolutionTest {
    /** Styling_Model §13: theme white text/gray background, group navy, button radius 12. */
    private fun cascadeWorkspace() = Fixtures.minimal().copy(
        styleProfiles = listOf(StyleProfile("theme-key", normal = StyleProperties(background = "#FF808080", foreground = "#FFFFFFFF"),
            pressed = StyleProperties(background = "#FFAAAAAA"))),
        themes = listOf(Theme("t", buttonStyleId = "theme-key")),
        keyboards = listOf(Fixtures.minimal().keyboards[0].copy(themeId = "t")),
        groups = Fixtures.minimal().groups.map { it.copy(styleOverride = StyleProperties(background = "#FF000080")) },
        buttons = Fixtures.minimal().buttons.map { if (it.id == "a") it.copy(styleOverride = StyleProperties(cornerRadiusDp = 12f)) else it },
    )

    private fun key(ws: Workspace, button: String) =
        (Compiler.compile(ws) as CompileResult.Ok).bundle.keyboards[0].groups.getValue("g").keys.first { it.buttonId == button }

    @Test fun cascadeMatchesStylingModelExample() {
        val k = key(cascadeWorkspace(), "a")
        assertEquals("#FFFFFFFF", k.base.style.foreground)
        assertEquals("#FF000080", k.base.style.background)
        assertEquals(12f, k.base.style.cornerRadiusDp)
        // Pressed variant from the theme profile applies on top.
        assertEquals("#FFAAAAAA", k.base.pressedStyle.background)
    }

    @Test fun sparseOverrideChangesOnlyNamedProperty() {
        val ws = cascadeWorkspace()
        val a = key(ws, "a").base.style
        val del = key(ws, "del").base.style
        assertEquals(a.copy(cornerRadiusDp = del.cornerRadiusDp), del)
    }

    @Test fun explainReportsProvenance() {
        val p = Compiler.explain(cascadeWorkspace(), "kb", "g", "a")!!
        assertTrue(p["style.background"]!!.startsWith("group 'g' override"))
        assertTrue(p["style.foreground"]!!.startsWith("theme"))
        assertTrue(p["style.cornerRadiusDp"]!!.startsWith("button 'a' override"))
        assertEquals("default", p["style.fontSizeSp"])
    }

    @Test fun stateVariantSelectsPresentationGenerically() {
        val k = key(Fixtures.minimal(), "a")
        assertEquals("a", k.face(mapOf("case" to "lower")).presentation.text)
        assertEquals("A", k.face(mapOf("case" to "upper")).presentation.text)
        assertEquals("commit-upper-a", k.face(mapOf("case" to "upper")).bindings[Trigger.TAP])
    }

    @Test fun feedbackMergesPerField() {
        val ws = Fixtures.minimal().copy(
            feedbackProfiles = listOf(FeedbackProfile("kb", haptic = true, sound = true), FeedbackProfile("grp", sound = false)),
            keyboards = listOf(Fixtures.minimal().keyboards[0].copy(feedbackProfileId = "kb")),
            groups = Fixtures.minimal().groups.map { it.copy(feedbackProfileId = "grp") },
            buttons = Fixtures.minimal().buttons.map { if (it.id == "del") it.copy(feedbackOverride = FeedbackProfile(hapticStrength = HapticStrength.STRONG)) else it },
        )
        val del = key(ws, "del").feedback
        assertTrue(del.haptic); assertFalse(del.sound); assertEquals(HapticStrength.STRONG, del.hapticStrength)
        assertEquals(HapticStrength.LIGHT, key(ws, "a").feedback.hapticStrength)
    }

    /** FEATURES §30: a custom key sound is one optional FeedbackProfile field, cascading like the others. */
    @Test fun feedbackSoundAssetCascadesAndDefaultsToSystemClick() {
        val m = Fixtures.minimal()
        val ws = m.copy(
            assets = listOf(Asset("tick", AssetType.AUDIO, "audio/wav", "builtin/tick.wav"), Asset("tock", AssetType.AUDIO, "audio/wav", "builtin/tock.wav")),
            feedbackProfiles = listOf(FeedbackProfile("kb", sound = true, soundAssetId = "tick")),
            keyboards = listOf(m.keyboards[0].copy(feedbackProfileId = "kb")),
            buttons = m.buttons.map { if (it.id == "del") it.copy(feedbackOverride = FeedbackProfile(soundAssetId = "tock")) else it },
        )
        assertEquals("tick", key(ws, "a").feedback.soundAssetId)
        assertTrue(key(ws, "a").feedback.sound)
        assertEquals("tock", key(ws, "del").feedback.soundAssetId)
        assertNull("no asset configured means the system click", key(m, "a").feedback.soundAssetId)
        assertEquals("button 'del' override", Compiler.explain(ws, "kb", "g", "del")!!["feedback.soundAssetId"])
    }

    @Test fun feedbackSoundMustBeAnExistingAudioAsset() {
        val m = Fixtures.minimal()
        fun issues(fp: FeedbackProfile, assets: List<Asset> = emptyList()) =
            Validator.validate(m.copy(assets = assets, feedbackProfiles = listOf(fp))).issues.map { it.rule }
        assertTrue("VAL-002" in issues(FeedbackProfile("f", soundAssetId = "missing")))
        assertTrue("VAL-013" in issues(FeedbackProfile("f", soundAssetId = "pic"), listOf(Asset("pic", AssetType.IMAGE, "image/png", "builtin/p.png"))))
        assertTrue(issues(FeedbackProfile("f", soundAssetId = "s"), listOf(Asset("s", AssetType.AUDIO, "audio/wav", "builtin/s.wav"))).none { it == "VAL-002" || it == "VAL-013" })
    }

    @Test fun compilationIsDeterministic() {
        val a = Compiler.compile(Fixtures.builtIn) as CompileResult.Ok
        val b = Compiler.compile(Codec.decode(Codec.encode(Fixtures.builtIn)).let { (it as Codec.Result.Ok).workspace }) as CompileResult.Ok
        assertEquals(a.hash, b.hash)
        assertEquals(a.bundle, Compiler.decode(a.json))
    }

    @Test fun declarationOrderDoesNotChangeCompiledOutput() {
        val ws = Fixtures.builtIn
        val shuffled = ws.copy(buttons = ws.buttons.shuffled(kotlin.random.Random(7)), effects = ws.effects.shuffled(kotlin.random.Random(7)),
            styleProfiles = ws.styleProfiles.reversed())
        assertEquals((Compiler.compile(ws) as CompileResult.Ok).hash, (Compiler.compile(shuffled) as CompileResult.Ok).hash)
    }

    /** CORE-001: renaming every id consistently leaves behavior unchanged (text typed by the same key presses). */
    @Test fun renamingIdsDoesNotChangeBehavior() {
        val json = Codec.encode(Fixtures.minimal())
        val renamed = json.replace("\"commit-a\"", "\"zz1\"").replace("\"shift\"", "\"zz2\"").replace("\"set-upper\"", "\"zz3\"")
            .replace("\"del\"", "\"zz4\"").replace("\"case\"", "\"zz5\"")
        val ws2 = (Codec.decode(renamed) as Codec.Result.Ok).workspace
        fun run(ws: Workspace): String {
            val b = (Compiler.compile(ws) as CompileResult.Ok).bundle
            val ed = FakeEditor()
            val s = dev.mollikey.core.runtime.KeyboardSession(b, null, ed, FakePlatform())
            s.tap("⇧"); s.tap("A"); s.tap("a"); s.tap("⌫"); s.tap("a")
            return ed.visible
        }
        assertEquals("Aa", run(Fixtures.minimal()))
        assertEquals(run(Fixtures.minimal()), run(ws2))
    }

    @Test fun rejectedWorkspaceDoesNotCompile() {
        val broken = Fixtures.minimal().copy(effects = emptyList())
        assertTrue(Compiler.compile(broken) is CompileResult.Rejected)
    }

    @Test fun codecRoundTripAndBounds() {
        val ws = Fixtures.builtIn
        assertEquals(ws, (Codec.decode(Codec.encode(ws)) as Codec.Result.Ok).workspace)
        assertTrue(Codec.decode("{\"schemaVersion\": 99}") is Codec.Result.Failure)
        assertTrue(Codec.decode("{\"unknownField\": 1}") is Codec.Result.Failure)
        assertTrue(Codec.decode("not json") is Codec.Result.Failure)
        assertTrue(Codec.decode("x".repeat(Codec.MAX_JSON_BYTES + 1)) is Codec.Result.Failure)
    }
}
