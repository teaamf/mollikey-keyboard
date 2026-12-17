package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.BuiltInSync
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** D54, D57: built-ins come from the app and may be changed; a newer app refreshes only unchanged ones; Restore puts them back. */
class BuiltInSyncTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")

    /** An older draft: words in the bar, one built-in key edited by hand, and a keyboard of the author's own. */
    private fun olderDraft(): Workspace {
        val now = Templates.workspace()
        return now.copy(
            builtInVersion = 0,
            buttons = now.buttons.map { if (it.id == "tool-paste") it.copy(presentation = Presentation(text = "Paste")) else it }
                .filter { it.id != "tool-tools" } + Button("mine", presentation = Presentation(text = "m")),
        )
    }

    @Test fun anOlderDraftGetsTheAppsBuiltInsAndKeepsItsOwn() {
        val synced = BuiltInSync.sync(olderDraft(), Templates.workspace())
        assertEquals(Templates.VERSION, synced.builtInVersion)
        assertEquals("paste", synced.buttons.first { it.id == "tool-paste" }.presentation.symbol)
        assertTrue("a missing built-in comes back", synced.buttons.any { it.id == "tool-tools" })
        assertEquals("the author's own key is untouched", Presentation(text = "m"), synced.buttons.first { it.id == "mine" }.presentation)
    }

    @Test fun loadingAnOlderDraftSyncsOnceAndSays() {
        val store = GenerationStore(tmp.root)
        store.saveDraft(Codec.encode(olderDraft()))
        val s = LocalConfigurationService(store) { Templates.workspace() }
        val d = s.draft()
        assertEquals("paste", d.workspace!!.buttons.first { it.id == "tool-paste" }.presentation.symbol)
        assertTrue(d.notes.any { "built-in keyboards were updated" in it })
    }

    @Test fun restoreUndoesHandEditsToBuiltInsAndCanItselfBeUndone() {
        val store = GenerationStore(tmp.root)
        store.saveDraft(Codec.encode(olderDraft().copy(builtInVersion = Templates.VERSION)))
        val s = LocalConfigurationService(store) { Templates.workspace() }
        assertEquals("same version: nothing synced", null, s.draft().workspace!!.buttons.first { it.id == "tool-paste" }.presentation.symbol)
        s.restoreBuiltIns().ok()
        assertEquals("paste", s.draft().workspace!!.buttons.first { it.id == "tool-paste" }.presentation.symbol)
        s.undo()
        assertEquals(null, s.draft().workspace!!.buttons.first { it.id == "tool-paste" }.presentation.symbol)
    }

    private fun svcAt(ws: Workspace) = GenerationStore(tmp.root).let { st -> st.saveDraft(Codec.encode(ws)); LocalConfigurationService(st) { Templates.workspace() } }
    private val pasteKey = ObjectRef(Kind.BUTTON, "tool-paste")

    @Test fun editsRecordAndUnrecordTheBuiltInsTheyChange() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
        assertTrue(s.editedBuiltIns().isEmpty())
        s.setLabel("tool-paste", "Paste", null).ok()
        assertEquals(setOf(pasteKey), s.editedBuiltIns())
        s.undo()
        assertTrue("undo: as shipped again", s.editedBuiltIns().isEmpty())
        s.setLabel("tool-paste", "Paste", null).ok()
        s.setLabel("tool-paste", null, BarTools.tool("paste").said).ok()
        assertTrue("changed back by hand: nothing to restore", s.editedBuiltIns().isEmpty())
    }

    @Test fun aNewerAppRefreshesOnlyUnchangedBuiltIns() {
        val edited = olderDraft().copy(editedBuiltIns = listOf("BUTTON:tool-paste"))
        val synced = BuiltInSync.sync(edited, Templates.workspace())
        assertEquals("the person's change stays", Presentation(text = "Paste"), synced.buttons.first { it.id == "tool-paste" }.presentation)
        assertTrue("an unchanged missing one still comes back", synced.buttons.any { it.id == "tool-tools" })
        assertEquals(listOf("BUTTON:tool-paste"), synced.editedBuiltIns)

        val s = svcAt(edited)
        val d = s.draft()
        assertEquals("through loading too", Presentation(text = "Paste"), d.workspace!!.buttons.first { it.id == "tool-paste" }.presentation)
        assertTrue(d.notes.any { "your changes to them are kept" in it })
    }

    private fun beforeShiftUpgrade(): Workspace {
        val stock = Templates.workspace()
        val shift = stock.buttons.single { it.id == "shift" }
        val legacyShift = shift.copy(bindings = shift.bindings.filter { it.trigger != Trigger.LONG_PRESS } +
            Binding(Trigger.DOUBLE_TAP, "caps-on"), stateVariants = shift.stateVariants.map { variant ->
            variant.copy(
                bindings = variant.bindings?.map { binding ->
                    if (binding.effectId == "latin-shift-unlock-reset") binding.copy(effectId = "caps-off") else binding
                },
                styleOverride = variant.styleOverride?.copy(foreground = null),
            )
        })
        return stock.copy(builtInVersion = 5, buttons = stock.buttons.map { if (it.id == shift.id) legacyShift else it },
            effects = stock.effects.filterNot { it is Effect.SetStateAndReset } + listOf(
                Effect.SetState("caps-on", "caps-lock", "on"), Effect.SetState("caps-off", "caps-lock", "off"),
            ))
    }

    @Test fun stockShiftRefreshesWhileAnAuthoredDoubleTapBindingKeepsItsOriginalAction() {
        val stock = Templates.workspace()
        val shift = stock.buttons.single { it.id == "shift" }
        val old = beforeShiftUpgrade()
        val legacyShift = old.buttons.single { it.id == shift.id }
        val service = svcAt(old)
        assertEquals(shift, service.draft().workspace!!.buttons.single { it.id == shift.id })
        assertTrue(service.activate() is dev.mollikey.core.config.ActivateResult.Activated)
        val editor = FakeEditor()
        val session = dev.mollikey.core.runtime.KeyboardSession(service.active().bundle, "english", editor, FakePlatform())
        session.tap("⇧", Trigger.LONG_PRESS)
        session.type("AB")
        assertEquals("AB", editor.visible)

        val edited = old.copy(editedBuiltIns = listOf("BUTTON:shift"))
        val synced = BuiltInSync.sync(edited, stock)
        assertEquals(legacyShift, synced.buttons.single { it.id == shift.id })
        assertEquals(Effect.SetState("caps-on", "caps-lock", "on"), synced.effects.single { it.id == "caps-on" })
    }

    @Test fun coldImeRefreshesThePublishedStockKeyAndLeavesThePendingDraftUnpublished() {
        val old = beforeShiftUpgrade()
        val store = GenerationStore(tmp.root)
        val previous = store.activate(Compiler.compile(old) as CompileResult.Ok, Codec.encode(old))
        val pending = Codec.encode(old.copy(keyboards = old.keyboards.map {
            if (it.id == "english") it.copy(name = "Unpublished edit") else it
        }))
        store.saveDraft(pending)

        val active = LocalConfigurationService(store) { Templates.workspace() }.active()
        assertNotEquals(previous, active.generation)
        assertEquals(pending, store.loadDraft())
        assertEquals(Codec.encode(old), store.sourceOf(previous))
        val upgraded = (Codec.decode(store.activeSource()!!) as Codec.Result.Ok).workspace
        assertEquals(old.keyboards, upgraded.keyboards)
        assertEquals(active.bundle, (Compiler.compile(upgraded) as CompileResult.Ok).bundle)
        val reopened = LocalConfigurationService(store) { Templates.workspace() }.active()
        assertEquals(active.generation, reopened.generation)
        val editor = FakeEditor()
        val session = dev.mollikey.core.runtime.KeyboardSession(reopened.bundle, "english", editor, FakePlatform())
        session.tap("⇧", Trigger.LONG_PRESS); session.type("AB")
        assertEquals("AB", editor.visible)
    }

    @Test fun aFailedColdStockUpgradeKeepsThePreviousPublication() {
        val source = Codec.encode(beforeShiftUpgrade())
        val old = (Codec.decode(source) as Codec.Result.Ok).workspace
        val store = GenerationStore(tmp.root)
        val previous = store.activate(Compiler.compile(old) as CompileResult.Ok, source)
        store.saveDraft(source)
        val blocker = java.io.File(tmp.root, "generations/.${previous + 1}.json.tmp")
        assertTrue(blocker.mkdir())

        val active = LocalConfigurationService(store) { Templates.workspace() }.active()
        assertEquals(previous, active.generation)
        assertEquals(previous, store.activeGeneration())
        assertEquals(source, store.activeSource())
        assertEquals(source, store.loadDraft())
        val shift = active.bundle.keyboard("english").groups.getValue("latin").keys.single { it.buttonId == "shift" }
        assertTrue(shift.face(emptyMap()).bindings.containsKey(Trigger.DOUBLE_TAP))
    }

    @Test fun draftUpgradeKeepsAnAuthoredEffectAtTheNewStockId() {
        val old = beforeShiftUpgrade()
        val custom = Effect.CommitText("latin-shift-lock-reset", "custom")
        val customKey = Button("my-special-key", bindings = listOf(Binding(Trigger.TAP, custom.id)))
        val s = svcAt(old.copy(buttons = old.buttons + customKey, effects = old.effects + custom))
        val updated = s.draft().workspace!!
        assertEquals(custom, updated.effects.single { it.id == custom.id })
        assertEquals(old.buttons.single { it.id == "shift" }, updated.buttons.single { it.id == "shift" })
        assertTrue(s.draft().report!!.isActivatable)
        val before = s.draftJson()
        assertTrue(s.restoreOriginal(ObjectRef(Kind.BUTTON, "shift")) is EditResult.Unavailable)
        assertTrue(s.restoreOriginal(ObjectRef(Kind.EFFECT, custom.id)) is EditResult.Unavailable)
        assertTrue(s.restoreBuiltIns() is EditResult.Unavailable)
        assertEquals(before, s.draftJson())

        val authoredShift = updated.buttons.single { it.id == "shift" }.copy(bindings = listOf(Binding(Trigger.LONG_PRESS, custom.id)))
        val authored = updated.copy(buttons = updated.buttons.map { if (it.id == "shift") authoredShift else it })
        assertThrows(dev.mollikey.core.edit.Refusal::class.java) { BuiltInSync.restoreAll(authored, Templates.workspace()) }
    }

    @Test fun aHandEditInTheJsonEditorCountsAsAChange() {
        val s = svcAt(olderDraft().copy(builtInVersion = Templates.VERSION))
        assertTrue(pasteKey in s.editedBuiltIns())
        assertTrue("a deleted built-in counts as changed too", ObjectRef(Kind.BUTTON, "tool-tools") in s.editedBuiltIns())
    }

    @Test fun restoreOriginalPutsBackOneObjectAndWhatItNeeds() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
        s.setLabel("tool-paste", "Paste", null).ok()
        s.setLabel("tool-undo", "Undo", null).ok()
        s.restoreOriginal(pasteKey).ok()
        val ws = s.draft().workspace!!
        assertEquals("paste", ws.buttons.first { it.id == "tool-paste" }.presentation.symbol)
        assertEquals("the other change stays", "Undo", ws.buttons.first { it.id == "tool-undo" }.presentation.text)
        assertEquals(setOf(ObjectRef(Kind.BUTTON, "tool-undo")), s.editedBuiltIns())
        s.undo()
        assertEquals("undoable", "Paste", s.draft().workspace!!.buttons.first { it.id == "tool-paste" }.presentation.text)
        assertTrue("an own object can't be restored", s.restoreOriginal(ObjectRef(Kind.BUTTON, "nope")) is EditResult.Unavailable)
    }

    @Test fun restoringABuiltInThatNeedsADeletedPartBringsThePartBack() {
        val now = Templates.workspace()
        val bar = now.keyboards.first { it.id == "english" }.toolbarGroupId!!
        val ws = now.copy(groups = now.groups.filter { it.id != bar }, keyboards = now.keyboards.map { it.copy(toolbarGroupId = null) })
        val back = BuiltInSync.restoreOriginal(ws, now, ObjectRef(Kind.KEYBOARD, "english"))
        assertEquals(bar, back.keyboards.first { it.id == "english" }.toolbarGroupId)
        assertTrue(back.groups.any { it.id == bar })
        assertNull("other keyboards are left as they are", back.keyboards.first { it.id != "english" }.toolbarGroupId)
    }

    @Test fun restoreAllForgetsEveryChange() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
        s.setLabel("tool-paste", "Paste", null).ok()
        s.addBarTool("english", "copy").ok()
        s.restoreBuiltIns().ok()
        assertTrue(s.editedBuiltIns().isEmpty())
        assertEquals(BarTools.defaults, s.barTools("english").map { it.second?.key })
    }

    @Test fun everyToolIsAKnownSymbolAndItsActionIsRecognised() {
        for (t in BarTools.catalog) {
            assertTrue(t.key, KeySymbols.isKnown(t.symbol))
            assertEquals(t, BarTools.matching(t.effect("x")))
        }
        assertTrue(BarTools.defaults.all { d -> BarTools.catalog.any { it.key == d } })
        assertEquals("a symbol is spoken by name when nothing else is said", "Voice typing", Presentation(symbol = "mic").spokenLabel)
    }

    private fun beforeSpaceScrubUpgrade(): Workspace {
        val stock = Templates.workspace()
        val legacySpace = stock.buttons.single { it.id == "space" }.let { space ->
            space.copy(bindings = space.bindings.filter { it.trigger.stepDirection == null })
        }
        return stock.copy(
            builtInVersion = 6,
            buttons = stock.buttons.map { if (it.id == "space") legacySpace else it },
            effects = stock.effects.filterNot { it.id == "move-cursor-left" || it.id == "move-cursor-right" },
        )
    }

    @Test fun version6DraftSyncsToCurrentVersionAndAddsSpaceCursorScrub() {
        val stock = Templates.workspace()
        assertEquals(8, Templates.VERSION)
        val old = beforeSpaceScrubUpgrade()
        val s = svcAt(old)
        val upgraded = s.draft().workspace!!
        assertEquals(8, upgraded.builtInVersion)
        assertEquals(stock.buttons.single { it.id == "space" }, upgraded.buttons.single { it.id == "space" })
        assertTrue(upgraded.effects.any { it == Effect.MoveCursor("move-cursor-left", CursorDirection.LEFT) })
        assertTrue(upgraded.effects.any { it == Effect.MoveCursor("move-cursor-right", CursorDirection.RIGHT) })
    }

    @Test fun editedSpaceIsPreservedWhenSyncingFromVersion6ToCurrentVersion() {
        val stock = Templates.workspace()
        val old = beforeSpaceScrubUpgrade()
        val legacySpace = old.buttons.single { it.id == "space" }
        val edited = old.copy(editedBuiltIns = listOf("BUTTON:space"))
        val synced = BuiltInSync.sync(edited, stock)
        assertEquals(8, synced.builtInVersion)
        assertEquals(legacySpace, synced.buttons.single { it.id == "space" })
        assertEquals(listOf("BUTTON:space"), synced.editedBuiltIns)
    }

    @Test fun version7DraftSyncsToVersion8WithLightThemeCandidateCommandForegroundAndMatchedPopups() {
        val stock = Templates.workspace()
        val v7 = stock.copy(
            builtInVersion = 7,
            layouts = stock.layouts.filterNot { it.id.startsWith("popup-row-") }
                .map { if (it.id == "popup-row") it.copy(columns = 6) else it },
            groups = stock.groups.map { if (it.id.startsWith("fr-") && it.id.endsWith("-popup")) it.copy(layoutId = "popup-row") else it },
            styleProfiles = stock.styleProfiles
                .filterNot { it.id == "light-candidate" }
                .map { if (it.id == "command-key") it.copy(normal = it.normal.copy(foreground = null)) else it },
            themes = stock.themes.map { if (it.id == "light") it.copy(candidateStyleId = null) else it },
        )
        val upgraded = svcAt(v7).draft().workspace!!
        assertEquals(8, upgraded.builtInVersion)
        assertEquals("#FFFFFFFF", upgraded.styleProfiles.single { it.id == "command-key" }.normal.foreground)
        assertEquals("#FF111114", upgraded.styleProfiles.single { it.id == "light-candidate" }.normal.foreground)
        assertEquals("light-candidate", upgraded.themes.single { it.id == "light" }.candidateStyleId)
        assertEquals("popup-row-1", upgraded.groups.single { it.id == "fr-c-popup" }.layoutId)
        assertEquals("popup-row", upgraded.groups.single { it.id == "fr-e-popup" }.layoutId)
        assertEquals(4, upgraded.layouts.single { it.id == "popup-row" }.columns)
    }
}
