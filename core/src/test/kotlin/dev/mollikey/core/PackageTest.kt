package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.ExportResult
import dev.mollikey.core.config.ImportResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.KeyboardPackage
import dev.mollikey.core.edit.KeyboardPackages
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** FEATURES §60, D34: a keyboard exported with exactly its dependency closure, and imported without surprises. */
class PackageTest {
    @get:Rule val tmp = TemporaryFolder()

    /**
     * The built-ins plus a fixture keyboard that uses **every** reference field of the model at least once, so the
     * exhaustiveness checks don't depend on what the built-ins happen to use.
     */
    private val builtIn = Templates.workspace().let { w ->
        w.copy(
            keyboards = w.keyboards + Keyboard("sink", "Every reference", listOf("sink-main", "sink-variant"), stateIds = listOf("sink-state"),
                languageProfileId = "sink-lang", feedbackProfileId = "sink-fb", themeId = "sink-theme"),
            layouts = w.layouts + Layout("sink-layout", rows = 1, columns = 9),
            groups = w.groups + Group("sink-main", layoutId = "sink-layout", feedbackProfileId = "sink-fb", styleProfileId = "sink-style",
                placements = (1..9).map { Placement("sink-b$it", 0, it - 1) }) +
                Group("sink-popup", layoutId = "sink-layout", placements = listOf(Placement("sink-b1", 0, 0))),
            groupVariants = w.groupVariants + GroupVariant("sink-variant", baseGroupId = "sink-main", overrides = listOf(
                VariantOverride("sink-b1", replaceWithButtonId = "sink-replacement"),
                VariantOverride("sink-b2", trigger = Trigger.LONG_PRESS, effectId = "sink-toggle"))),
            buttons = w.buttons + listOf(
                Button("sink-b1", presentation = Presentation("1", imageAssetId = "sink-image"),
                    bindings = listOf(Binding(Trigger.TAP, "sink-set")), feedbackProfileId = "sink-fb", styleProfileId = "sink-style",
                    feedbackOverride = FeedbackProfile(soundAssetId = "sink-sound"),
                    stateVariants = listOf(StateVariant(StateCondition("sink-state", "b"), presentation = Presentation("1b", imageAssetId = "sink-image2"),
                        bindings = listOf(Binding(Trigger.TAP, "sink-nav"))))),
                Button("sink-b2", presentation = Presentation("2", iconAssetId = "sink-icon"), bindings = listOf(Binding(Trigger.TAP, "sink-popup-fx"))),
                Button("sink-b3", presentation = Presentation("3"), bindings = listOf(Binding(Trigger.TAP, "sink-lang-fx"))),
                Button("sink-b4", presentation = Presentation("4"), bindings = listOf(Binding(Trigger.TAP, "sink-asset-fx"))),
                Button("sink-b5", presentation = Presentation("5"), bindings = listOf(Binding(Trigger.TAP, "sink-say"))),
                Button("sink-b6", presentation = Presentation("6"), bindings = listOf(Binding(Trigger.TAP, "sink-toggle"))),
                Button("sink-b7", presentation = Presentation("7"), bindings = listOf(Binding(Trigger.TAP, "sink-commit"))),
                Button("sink-b8", presentation = Presentation("8"), bindings = listOf(Binding(Trigger.TAP, "sink-home"))),
                Button("sink-b9", presentation = Presentation("9"), bindings = listOf(Binding(Trigger.TAP, "sink-set-b"))),
                Button("sink-replacement", presentation = Presentation("R"), bindings = listOf(Binding(Trigger.TAP, "sink-commit"))),
            ),
            effects = w.effects + listOf(
                Effect.SetState("sink-set", "sink-state", "a"), Effect.SetState("sink-set-b", "sink-state", "b"), Effect.ToggleState("sink-toggle", "sink-state"),
                Effect.Navigate("sink-nav", "sink-variant"), Effect.ShowPopup("sink-popup-fx", "sink-popup"), Effect.SetInputMethod("sink-lang-fx", "sink-lang"),
                Effect.DeliverAsset("sink-asset-fx", "sink-sound"), Effect.DeliverCommunicationPayload("sink-say", "sink-payload"),
                Effect.CommitText("sink-commit", "x"), Effect.NavigateHome("sink-home"),
            ),
            states = w.states + StateDef("sink-state", listOf("a", "b"), "a"),
            assets = w.assets + listOf(
                Asset("sink-icon", AssetType.ICON, "image/png", "builtin/help.png"), Asset("sink-image", AssetType.IMAGE, "image/png", "builtin/yes.png"),
                Asset("sink-image2", AssetType.IMAGE, "image/png", "builtin/no.png"), Asset("sink-sound", AssetType.AUDIO, "audio/wav", "builtin/chime.wav"),
                Asset("sink-payload-image", AssetType.IMAGE, "image/png", "builtin/food.png"), Asset("sink-payload-audio", AssetType.AUDIO, "audio/wav", "builtin/chime.wav"),
                Asset("sink-fb-sound", AssetType.AUDIO, "audio/wav", "builtin/chime.wav")),
            feedbackProfiles = w.feedbackProfiles + FeedbackProfile("sink-fb", sound = true, soundAssetId = "sink-fb-sound"),
            styleProfiles = w.styleProfiles + (1..6).map { StyleProfile(if (it == 6) "sink-style" else "sink-style-$it", normal = StyleProperties(background = "#FF10101$it")) },
            themes = w.themes + Theme("sink-theme", keyboardStyleId = "sink-style-1", groupStyleId = "sink-style-2", buttonStyleId = "sink-style-3",
                popupStyleId = "sink-style-4", candidateStyleId = "sink-style-5"),
            payloads = w.payloads + CommunicationPayload("sink-payload", text = "hi", imageAssetId = "sink-payload-image", audioAssetId = "sink-payload-audio",
                deliveryPolicyId = "sink-policy"),
            deliveryPolicies = w.deliveryPolicies + DeliveryPolicy("sink-policy", playAudio = true, commitText = true),
            languageProfiles = w.languageProfiles + LanguageProfile("sink-lang", "en", listOf("sink-script")),
            writingSystems = w.writingSystems + WritingSystem("sink-script", "Latn"),
        )
    }
    private val keyboardIds = builtIn.keyboards.map { it.id }

    @Test fun theFixtureIsValidAndUsesEveryReferenceField() {
        assertTrue(Validator.validate(builtIn).errors.toString(), Validator.validate(builtIn).errors.isEmpty())
        val kindsReferenced = References.objects(export("sink").workspace).flatMap { References.referencesOf(it.second) }.map { it.kind }.toSet()
        assertEquals("every kind except KEYBOARD is referenced", Kind.entries.toSet() - Kind.KEYBOARD, kindsReferenced)
    }

    private fun export(id: String, ws: Workspace = builtIn) = KeyboardPackages.export(ws, id)!!

    /** Order-insensitive view of a workspace, for comparing configurations that were merged in a different order. */
    private fun normalized(ws: Workspace): Map<ObjectRef, Any> = References.objects(ws).toMap()

    private fun compiled(ws: Workspace) = (Compiler.compile(ws) as? CompileResult.Ok ?: error("did not compile: ${Validator.validate(ws).errors}")).bundle

    // --- Closure ---------------------------------------------------------------------------------------------------

    @Test fun everyBuiltInKeyboardExportsASelfContainedPackageWithOneKeyboard() {
        for (id in keyboardIds) {
            val p = export(id)
            assertEquals(id, listOf(id), p.workspace.keyboards.map { it.id })
            assertEquals(id, emptyList<String>(), KeyboardPackages.check(p))
            assertTrue("$id compiles on its own", Compiler.compile(p.workspace) is CompileResult.Ok)
        }
    }

    /** Minimal: every object in the closure is needed; removing any one leaves a dangling reference. */
    @Test fun theClosureContainsNothingUnneeded() {
        for (id in keyboardIds) {
            val p = export(id)
            for ((ref, _) in References.objects(p.workspace)) {
                if (ref.kind == Kind.KEYBOARD) continue
                val without = References.objects(p.workspace).filter { it.first != ref }.map { it.first }.toSet()
                val smaller = filterTo(p.workspace, without)
                assertTrue("$id: $ref is not referenced by anything in the package",
                    Validator.validate(smaller).errors.any { it.rule == "VAL-002" })
            }
        }
    }

    private fun filterTo(ws: Workspace, keep: Set<ObjectRef>): Workspace {
        val kept = References.objects(ws).filter { it.first in keep }
        return Workspace(
                keyboards = kept.mapNotNull { it.second as? Keyboard }, groups = kept.mapNotNull { it.second as? Group },
                groupVariants = kept.mapNotNull { it.second as? GroupVariant }, layouts = kept.mapNotNull { it.second as? Layout },
                buttons = kept.mapNotNull { it.second as? Button }, effects = kept.mapNotNull { it.second as? Effect },
                states = kept.mapNotNull { it.second as? StateDef }, assets = kept.mapNotNull { it.second as? Asset },
                feedbackProfiles = kept.mapNotNull { it.second as? FeedbackProfile }, styleProfiles = kept.mapNotNull { it.second as? StyleProfile },
                themes = kept.mapNotNull { it.second as? Theme }, payloads = kept.mapNotNull { it.second as? CommunicationPayload },
                deliveryPolicies = kept.mapNotNull { it.second as? DeliveryPolicy }, languageProfiles = kept.mapNotNull { it.second as? LanguageProfile },
                writingSystems = kept.mapNotNull { it.second as? WritingSystem },
            )
    }

    /** Dependencies, not dependents: a shared group comes along; the other keyboards sharing it do not. */
    @Test fun sharedGroupsComeAlongButTheirOtherUsersDoNot() {
        val english = export("english").workspace
        assertTrue("symbols" in english.groups.map { it.id })
        assertEquals(listOf("english"), english.keyboards.map { it.id })
        assertFalse("hangul" in english.groups.map { it.id })
        assertFalse("zh-pinyin" in english.languageProfiles.map { it.id })
        assertTrue("a keyboard of 'english' has no business with AAC payloads", english.payloads.isEmpty())
        val aac = export("communication").workspace
        assertTrue(aac.payloads.isNotEmpty()); assertTrue(aac.assets.isNotEmpty())
    }

    // --- Round trips -----------------------------------------------------------------------------------------------

    @Test fun exportImportIntoAnEmptyWorkspaceIsExact() {
        for (id in keyboardIds) {
            val p = export(id)
            val text = KeyboardPackages.encode(p)
            val (decoded, problem) = KeyboardPackages.decode(text)
            assertNull(problem)
            val merged = KeyboardPackages.merge(Workspace(), decoded!!)
            assertTrue("$id: nothing renamed in an empty workspace", merged.renamed.isEmpty())
            assertEquals(id, merged.keyboardId)
            assertEquals("$id: ids, graph and order preserved", p.workspace, merged.workspace)
            assertEquals("$id: exporting again gives the same package", text, KeyboardPackages.encode(export(id, merged.workspace)))
        }
    }

    @Test fun importingIntoTheSameConfigurationReusesEverything() {
        val merged = KeyboardPackages.merge(builtIn, export("english"))
        assertTrue(merged.renamed.isEmpty())
        assertEquals(0, merged.added)
        assertEquals(builtIn, merged.workspace)
    }

    /**
     * Collisions: the target has an 'english' keyboard whose 'a' types "å" and whose name differs. The package's
     * objects that differ, and everything referring to them, are renamed; identical ones are reused; nothing existing
     * changes; and the imported keyboard behaves like the exported one.
     */
    @Test fun collidingIdsAreRenamedReferencesRewrittenAndNothingExistingChanges() {
        val target = builtIn.copy(
            keyboards = builtIn.keyboards.map { if (it.id == "english") it.copy(name = "Mine") else it },
            effects = builtIn.effects.map { if (it is Effect.SendInputToken && it.token == "a") it.copy(token = "å") else it },
        )
        val p = export("english")
        val merged = KeyboardPackages.merge(target, p)
        // Nothing existing changed: every target object is still there, identical, at its id.
        val after = normalized(merged.workspace)
        for ((ref, obj) in References.objects(target)) assertEquals("$ref unchanged", obj, after[ref])
        // The changed effect, the keys using it, their groups and the keyboard were renamed; the rest reused.
        val aEffect = builtIn.effects.first { it is Effect.SendInputToken && it.token == "a" }.id
        assertTrue(ObjectRef(Kind.EFFECT, aEffect) in merged.renamed)
        assertTrue(ObjectRef(Kind.KEYBOARD, "english") in merged.renamed)
        assertTrue(ObjectRef(Kind.GROUP, "latin") in merged.renamed)
        assertTrue("symbols don't use 'a' and are reused", ObjectRef(Kind.GROUP, "symbols") in merged.reused)
        assertNotEquals("english", merged.keyboardId)
        // Behaviour: the imported keyboard types "a"; the existing one still types "å".
        val bundle = compiled(merged.workspace)
        fun typeA(kb: String): String { val ed = FakeEditor(); KeyboardSession(bundle, kb, ed, FakePlatform()).type("a"); return ed.visible }
        assertEquals("a", typeA(merged.keyboardId))
        assertEquals("å", typeA("english"))
        // Structure: exporting the imported keyboard and undoing the renames gives back exactly the original package.
        val inverse = merged.renamed.entries.associate { (ref, new) -> ObjectRef(ref.kind, new) to ref.id }
        val back = References.rewrite(export(merged.keyboardId, merged.workspace).workspace,
            References.Mapper { k, id -> inverse[ObjectRef(k, id)] ?: id })
        assertEquals(normalized(p.workspace), normalized(back))
    }

    @Test fun identicalContentUnderDifferentIdsIsNeverMerged() {
        val copyOfSpace = builtIn.buttons.first { it.id == "space" }.copy(id = "my-space")
        val target = builtIn.copy(buttons = builtIn.buttons + copyOfSpace)
        val merged = KeyboardPackages.merge(target, export("english"))
        assertTrue(merged.workspace.buttons.any { it.id == "my-space" })
        assertTrue(merged.workspace.buttons.any { it.id == "space" })
    }

    /**
     * Exhaustiveness of the reference rewrite: rename every object of every built-in keyboard's package into an empty
     * workspace, where the old ids don't exist, so any reference the rewrite misses dangles. Nothing may dangle,
     * compiled keys must be identical apart from ids, and typing on every key must behave the same.
     */
    @Test fun renamingEveryIdChangesNoBehaviour() {
        for (id in keyboardIds) {
            val p = export(id)
            val merged = KeyboardPackages.merge(Workspace(), p, renameAll = true)
            val oldIds = References.objects(p.workspace).map { it.first }.toSet()
            assertTrue("$id: no old id survives anywhere", References.objects(merged.workspace).none { it.first in oldIds })
            assertEquals(id, References.objects(p.workspace).size, merged.renamed.size)
            assertTrue("$id: nothing dangles", Validator.validate(merged.workspace).errors.isEmpty())
            val original = compiled(builtIn).keyboard(id)
            val bundle = compiled(merged.workspace)
            val renamed = bundle.keyboard(merged.keyboardId)
            val back = merged.renamed.entries.associate { (ref, new) -> new to ref.id }
            // Keys derived from a group variant have composite compiled ids ("button@variant"): map each part.
            fun unrename(s: String?) = s?.split('@')?.joinToString("@") { back[it] ?: it }
            assertEquals(original.groups.keys, renamed.groups.keys.map { unrename(it) }.toSet())
            for ((gid, g) in original.groups) {
                val rg = renamed.groups.getValue(merged.renamed[ObjectRef(Kind.GROUP, gid)]!!)
                assertEquals("$id/$gid key count", g.keys.size, rg.keys.size)
                for ((k, rk) in g.keys.zip(rg.keys)) {
                    assertEquals("$id/$gid/${k.buttonId}", k.buttonId, unrename(rk.buttonId))
                    assertEquals(k.base.presentation.copy(iconAssetId = null, imageAssetId = null),
                        rk.base.presentation.copy(iconAssetId = null, imageAssetId = null))
                    assertEquals(k.base.presentation.imageAssetId, unrename(rk.base.presentation.imageAssetId))
                    assertEquals(k.base.style, rk.base.style); assertEquals(k.feedback.copy(soundAssetId = null), rk.feedback.copy(soundAssetId = null))
                    assertEquals(k.base.bindings.mapValues { it.value }, rk.base.bindings.mapValues { unrename(it.value) })
                    // Same effect behind each binding, apart from ids.
                    for ((t, eid) in k.base.bindings) {
                        val e = compiled(builtIn).effects.getValue(eid)
                        val re = bundle.effects.getValue(rk.base.bindings.getValue(t))
                        assertEquals("$id/${k.buttonId}/$t", References.rewriteObject(e, References.identity, References.identity),
                            References.rewriteObject(re, References.Mapper { _, x -> unrename(x)!! }, References.Mapper { _, x -> unrename(x)!! }))
                    }
                }
            }
            // And behaviour: tapping every key of the first group produces the same text.
            val ed1 = FakeEditor(); val s1 = KeyboardSession(compiled(builtIn), id, ed1, FakePlatform())
            val ed2 = FakeEditor(); val s2 = KeyboardSession(bundle, merged.keyboardId, ed2, FakePlatform())
            for ((k1, k2) in s1.activeGroup.keys.zip(s2.activeGroup.keys)) {
                if (Trigger.TAP !in s1.face(k1).bindings) continue
                s1.trigger(k1, Trigger.TAP); s2.trigger(k2, Trigger.TAP)
                s1.showGroup(original.initialGroupId); s2.showGroup(renamed.initialGroupId); s1.closePopup(); s2.closePopup()
            }
            assertEquals(id, ed1.visible, ed2.visible)
        }
    }

    // --- Package integrity and the service ---------------------------------------------------------------------------

    @Test fun unusablePackagesAreRejectedBeforeMerging() {
        val p = export("english")
        assertTrue(KeyboardPackages.check(p.copy(format = "something-else")).isNotEmpty())
        assertTrue(KeyboardPackages.check(p.copy(version = 99)).isNotEmpty())
        assertTrue(KeyboardPackages.check(p.copy(workspace = p.workspace.copy(keyboards = p.workspace.keyboards + builtIn.keyboards.first { it.id == "french" }))).isNotEmpty())
        val notSelfContained = p.copy(workspace = p.workspace.copy(layouts = emptyList()))
        assertTrue(KeyboardPackages.check(notSelfContained).any { "Not self-contained" in it })
        assertNotNull(KeyboardPackages.decode("{ nope").second)
    }

    /** Found in the manual device check: the identifying fields must be in the file, and a file without them is refused. */
    @Test fun theFileAlwaysSaysWhatItIs() {
        val text = KeyboardPackages.encode(export("english"))
        assertTrue(text.contains(""""format": "${KeyboardPackage.FORMAT}""""))
        assertTrue(text.contains(""""version": ${KeyboardPackage.VERSION}"""))
        val unlabelled = """{"keyboardId": "english", "workspace": ${Codec.encode(export("english").workspace)}}"""
        assertNull("a file without format and version is not a package", KeyboardPackages.decode(unlabelled).first)
    }

    /** A legacy store path (neither built in nor a MolliKey-owned "user/" file, which archives carry, D40) is named. */
    @Test fun assetsOutsideTheBuiltInStoreAreNamedNotSilentlyDropped() {
        val ws = builtIn.copy(assets = builtIn.assets.map { if (it.id == "audio-chime") it.copy(path = "sounds/chime.wav") else it })
        val notes = export("communication", ws).notes
        assertTrue(notes.toString(), notes.single().contains("audio-chime"))
    }

    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }

    @Test fun serviceImportSavesTheDraftOnlyAndNeverActivates() {
        val s = svc()
        val activeBefore = s.active().generation
        val exported = s.exportKeyboard("english") as ExportResult.Exported
        s.setLabel("key-a", "A!", null)                                      // make the draft differ, so ids collide
        val r = s.importKeyboard(exported.json)
        assertTrue("$r", r is ImportResult.Imported)
        r as ImportResult.Imported
        assertTrue(r.renamed > 0)
        assertTrue(r.keyboardId in s.draft().workspace!!.keyboards.map { it.id })
        assertEquals("never activated", activeBefore, s.active().generation)
        assertTrue(s.activate() is ActivateResult.Activated)
        assertTrue(r.keyboardId in s.active().bundle.keyboards.map { it.id })
    }

    @Test fun serviceRejectsBadPackagesWithoutTouchingTheDraft() {
        val s = svc()
        val before = s.draftJson()
        assertTrue(s.importKeyboard("{}") is ImportResult.Rejected)
        assertTrue(s.importKeyboard(Codec.encode(builtIn)) is ImportResult.Rejected)   // a whole workspace is not a package
        assertEquals(before, s.draftJson())
        assertTrue(s.exportKeyboard("no-such-keyboard") is ExportResult.Unavailable)
    }

    @Test fun anImportWriteFailurePreservesTheDraftAndGivesARecoveryAction() {
        val config = svc()
        val published = config.activate() as ActivateResult.Activated
        val exported = config.exportKeyboard("english") as ExportResult.Exported
        val before = config.draftJson()
        val blocker = java.io.File(tmp.root, ".workspace.json.tmp")
        assertTrue(blocker.mkdir())
        val failure = config.importKeyboard(exported.json) as ImportResult.Unavailable
        assertEquals("Could not save this keyboard. Try importing the file again.", failure.message)
        assertEquals(before, config.draftJson())
        assertFalse(config.canUndo())
        assertEquals(published.generation, config.active().generation)
        assertTrue(blocker.delete())
        assertTrue(config.importKeyboard(exported.json) is ImportResult.Imported)
    }

    @Test fun exportWithSetKeyboardDoesNotPullOtherKeyboardsWhileSelfTargetingExportsCleanly() {
        val base = builtIn
        val layout = Layout("switch-pkg-grid", 1, 2)
        val selfBtn = Button("switch-self", presentation = Presentation("Self"), bindings = listOf(Binding(Trigger.TAP, "fx-self")))
        val otherBtn = Button("switch-other", presentation = Presentation("Other"), bindings = listOf(Binding(Trigger.TAP, "fx-other")))
        val grp = Group("switch-pkg-group", layoutId = layout.id, placements = listOf(Placement(selfBtn.id, 0, 0), Placement(otherBtn.id, 0, 1)))
        val kb = Keyboard("switch-pkg-kb", "Switch Pkg", listOf(grp.id))
        val ws = base.copy(
            keyboards = base.keyboards + kb,
            layouts = base.layouts + layout,
            groups = base.groups + grp,
            buttons = base.buttons + listOf(selfBtn, otherBtn),
            effects = base.effects + listOf(Effect.SetKeyboard("fx-self", kb.id), Effect.SetKeyboard("fx-other", "english")),
        )
        val pkg = KeyboardPackages.export(ws, kb.id)!!
        assertEquals(listOf(kb.id), pkg.workspace.keyboards.map { it.id })
        assertTrue(KeyboardPackages.check(pkg).any { "Not self-contained" in it })

        // Self-targeting only: exports as a valid single-keyboard package and renames cleanly.
        val selfOnlyGrp = grp.copy(placements = listOf(Placement(selfBtn.id, 0, 0)))
        val selfOnlyWs = ws.copy(groups = base.groups + selfOnlyGrp, effects = base.effects + Effect.SetKeyboard("fx-self", kb.id))
        val selfPkg = KeyboardPackages.export(selfOnlyWs, kb.id)!!
        assertEquals(emptyList<String>(), KeyboardPackages.check(selfPkg))
        val imported = KeyboardPackages.merge(base, selfPkg, renameAll = true)
        val renamedEffect = imported.workspace.effects.filterIsInstance<Effect.SetKeyboard>().single()
        assertEquals(imported.keyboardId, renamedEffect.keyboardId)
        assertNotEquals(kb.id, imported.keyboardId)
    }

    @Test fun codecAndPackageDecodeSanitizeInternalExceptionDetails() {
        val badJson = """{"schemaVersion": "not-an-int"}"""
        val codecFailure = dev.mollikey.core.model.Codec.decode(badJson) as dev.mollikey.core.model.Codec.Result.Failure
        assertFalse("must not leak serializer class/path internals", codecFailure.message.contains("SerializationException") || codecFailure.message.contains("kotlinx") || codecFailure.message.contains("$."))
        val pkgFailure = KeyboardPackages.decode(badJson).second!!
        assertFalse("must not leak serializer class/path internals", pkgFailure.contains("SerializationException") || pkgFailure.contains("kotlinx") || pkgFailure.contains("$."))
    }
}
