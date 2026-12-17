package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.ImportResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.Editing
import dev.mollikey.core.edit.KeyboardPackages
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.GestureRecognizer
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** SPEC §5 interaction layer: REPEAT, timing cascade, exclusivity. */
class InteractionTest {
    @get:Rule val files = TemporaryFolder()
    private val ok = Fixtures.minimal()

    @Test fun builtInDeleteRepeatsWithDefaultTiming() {
        val del = Fixtures.bundle.keyboard("english").groups.getValue("latin").keys.first { it.buttonId == "delete" }
        assertEquals("delete-backward", del.base.bindings[Trigger.REPEAT])
        assertEquals(400L, del.timing.repeatInitialDelayMs); assertEquals(60L, del.timing.repeatIntervalMs)
    }

    @Test fun heldDeleteRemovesOneGraphemePerRepeat() {
        val ed = FakeEditor(); val s = Fixtures.session("english", ed)
        s.type("hello")
        s.tap("⌫", Trigger.REPEAT); s.tap("⌫", Trigger.REPEAT); s.tap("⌫", Trigger.REPEAT)
        assertEquals("he", ed.visible)
    }

    @Test fun timingCascadesPerFieldWithProvenance() {
        val ws = ok.copy(
            keyboards = listOf(ok.keyboards[0].copy(interaction = InteractionTiming(repeatIntervalMs = 100))),
            groups = ok.groups.map { it.copy(interaction = InteractionTiming(repeatInitialDelayMs = 300)) },
            buttons = ok.buttons.map { if (it.id == "del") it.copy(interaction = InteractionTiming(repeatIntervalMs = 40)) else it },
        )
        val keys = (Compiler.compile(ws) as CompileResult.Ok).bundle.keyboards[0].groups.getValue("g").keys
        val del = keys.first { it.buttonId == "del" }.timing
        val a = keys.first { it.buttonId == "a" }.timing
        assertEquals(40L, del.repeatIntervalMs); assertEquals(300L, del.repeatInitialDelayMs); assertEquals(450L, del.longPressMs)
        assertEquals(100L, a.repeatIntervalMs)
        val why = Compiler.explain(ws, "kb", "g", "del")!!
        assertEquals("button 'del'", why["interaction.repeatIntervalMs"])
        assertEquals("group 'g'", why["interaction.repeatInitialDelayMs"])
        assertEquals("default", why["interaction.longPressMs"])
    }

    @Test fun val022LongPressAndRepeatAreExclusive() {
        val both = ok.copy(buttons = ok.buttons.map {
            if (it.id == "del") it.copy(bindings = it.bindings + Binding(Trigger.REPEAT, "delete") + Binding(Trigger.LONG_PRESS, "delete")) else it
        })
        assertTrue("VAL-022" in Validator.validate(both).errors.map { it.rule })
        val viaVariant = ok.copy(buttons = ok.buttons.map {
            if (it.id == "a") it.copy(bindings = it.bindings + Binding(Trigger.REPEAT, "commit-a"),
                stateVariants = it.stateVariants.map { v -> v.copy(bindings = v.bindings.orEmpty() + Binding(Trigger.LONG_PRESS, "delete")) }) else it
        })
        assertTrue("VAL-022" in Validator.validate(viaVariant).errors.map { it.rule })
    }

    @Test fun timingRangesAreValidated() {
        val bad = ok.copy(groups = ok.groups.map { it.copy(interaction = InteractionTiming(repeatIntervalMs = 1)) })
        assertTrue("VAL-012" in Validator.validate(bad).errors.map { it.rule })
    }

    @Test fun steppedDragRoutesAnOrdinaryLetterThroughTheCompiledBinding() {
        val trigger = Trigger.DRAG_STEP_RIGHT
        val edited = Editing.setInteractionBinding(ok, "a", trigger, Effect.MoveCursor("", CursorDirection.RIGHT), 12f)
        val source = (Codec.decode(Codec.encode(edited)) as Codec.Result.Ok).workspace
        val bundle = (Compiler.compile(source) as CompileResult.Ok).bundle
        val editor = FakeEditor()
        val session = KeyboardSession(bundle, "kb", editor, FakePlatform())
        val key = session.activeGroup.keys.first { it.buttonId == "a" }
        val face = session.face(key)
        assertEquals(12f, face.stepDistancesDp[trigger])
        val gesture = GestureRecognizer()
        gesture.down(key, face.bindings.keys, key.timing, 5f, 0f, 0, face.stepDistancesDp)
        val steps = gesture.move(33f, 0f) as GestureRecognizer.Output.DragSteps
        repeat(steps.count) { assertTrue(session.trigger(key, steps.trigger)) }
        assertEquals(listOf(CursorDirection.RIGHT, CursorDirection.RIGHT), editor.moves)
        assertEquals(GestureRecognizer.Output.None, gesture.up(33f, 0f, 150, true))
        assertEquals("", editor.visible)
    }

    @Test fun steppedDragDistanceValidationAndStateOverrideRemainSparse() {
        val trigger = Trigger.DRAG_STEP_RIGHT
        val effect = Effect.MoveCursor("", CursorDirection.RIGHT)
        val valid = Editing.setInteractionBinding(ok, "a", trigger, effect, 16f)
        val button = valid.buttons.first { it.id == "a" }
        val inherited = button.bindings.single { it.trigger == trigger }
        val upper = button.stateVariants.single()
        fun withVariant(distance: Float?) = valid.copy(buttons = valid.buttons.map {
            if (it.id != "a") it else button.copy(stateVariants = listOf(upper.copy(bindings = upper.bindings.orEmpty() + inherited.copy(stepDistanceDp = distance))))
        })
        fun face(ws: Workspace) = (Compiler.compile(ws) as CompileResult.Ok).bundle.keyboard("kb").groups.getValue("g").keys
            .first { it.buttonId == "a" }.face(mapOf("case" to "upper"))
        assertEquals(16f, face(withVariant(null)).stepDistancesDp[trigger])
        assertEquals(8f, face(withVariant(8f)).stepDistancesDp[trigger])
        assertTrue(Validator.validate(withVariant(0f)).errors.any { it.rule == "VAL-033" })
        val invalidTap = Editing.setInteractionBinding(ok, "a", Trigger.TAP, effect, 8f)
        assertTrue(Validator.validate(invalidTap).errors.any { it.rule == "VAL-033" })
    }

    @Test fun steppedDragDistanceSurvivesHistoryAndKeyboardPackageImport() {
        val trigger = Trigger.DRAG_STEP_RIGHT
        val effect = Effect.MoveCursor("", CursorDirection.RIGHT)
        val source = LocalConfigurationService(GenerationStore(files.newFolder())) { ok }
        fun binding() = source.draft().workspace!!.buttons.single { it.id == "a" }.bindings.singleOrNull { it.trigger == trigger }
        assertTrue(source.setInteractionBinding("a", trigger, effect, 14.5f) is EditResult.Applied)
        assertEquals(14.5f, binding()!!.stepDistanceDp)
        assertTrue(source.undo() is EditResult.Applied)
        assertNull(binding())
        assertTrue(source.redo() is EditResult.Applied)
        assertEquals(14.5f, binding()!!.stepDistanceDp)

        val pkg = KeyboardPackages.export(source.draft().workspace!!, "kb")!!
        val destination = LocalConfigurationService(GenerationStore(files.newFolder()), builtIn = Templates::workspace)
        val imported = destination.importKeyboard(KeyboardPackages.encode(pkg)) as ImportResult.Imported
        val ws = destination.draft().workspace!!
        val compiled = (Compiler.compile(ws) as CompileResult.Ok).bundle.keyboard(imported.keyboardId)
        val face = compiled.groups.getValue(compiled.initialGroupId).keys.first { trigger in it.base.bindings }.base
        assertEquals(14.5f, face.stepDistancesDp[trigger])
        assertEquals(effect.copy(id = face.bindings.getValue(trigger)), ws.effects.single { it.id == face.bindings.getValue(trigger) })
    }

    @Test fun groupVariantChangesOnlyItsOwnStepDistance() {
        val trigger = Trigger.DRAG_STEP_RIGHT
        val effect = Effect.MoveCursor("", CursorDirection.RIGHT)
        val source = Editing.setInteractionBinding(ok, "a", trigger, effect, 16f)
        val binding = source.buttons.first { it.id == "a" }.bindings.single { it.trigger == trigger }
        fun withGroupStep(distance: Float?) = source.copy(
            keyboards = source.keyboards.map { it.copy(groupIds = it.groupIds + "g-variant") },
            groupVariants = listOf(GroupVariant("g-variant", baseGroupId = "g",
                overrides = listOf(VariantOverride("a", trigger = trigger, effectId = binding.effectId, stepDistanceDp = distance)))),
        )
        val bundled = (Compiler.compile(withGroupStep(10f)) as CompileResult.Ok).bundle.keyboard("kb")
        fun step(group: String) = bundled.groups.getValue(group).keys.single { trigger in it.base.bindings }.base.stepDistancesDp[trigger]
        assertEquals(16f, step("g"))
        assertEquals(10f, step("g-variant"))
        assertTrue(Validator.validate(withGroupStep(401f)).errors.any { it.rule == "VAL-033" })
    }

    @Test fun aPopupKeyCanDispatchMultipleTouchDragStepsBeforeOrdinaryDismissal() {
        val trigger = Trigger.DRAG_STEP_RIGHT
        val fixture = ok.copy(
            groups = ok.groups + Group("pop", layoutId = "l", placements = listOf(Placement("p", 0, 0))),
            buttons = ok.buttons.map {
                if (it.id == "a") it.copy(bindings = it.bindings + Binding(Trigger.LONG_PRESS, "show")) else it
            } + Button("p", presentation = Presentation("P"), bindings = listOf(Binding(trigger, "right"))),
            effects = ok.effects + listOf(Effect.ShowPopup("show", "pop"), Effect.MoveCursor("right", CursorDirection.RIGHT)),
        )
        val editor = FakeEditor()
        val session = KeyboardSession((Compiler.compile(fixture) as CompileResult.Ok).bundle, "kb", editor, FakePlatform())
        session.tap("a", Trigger.LONG_PRESS)
        val popupKey = session.popupGroup!!.keys.single()
        assertTrue(session.triggerDragStep(popupKey, trigger))
        assertTrue(session.triggerDragStep(popupKey, trigger))
        assertEquals("pop", session.state.popupGroupId)
        assertEquals(listOf(CursorDirection.RIGHT, CursorDirection.RIGHT), editor.moves)
        assertTrue(session.trigger(popupKey, trigger))
        assertNull(session.popupGroup)
    }

    @Test fun builtInSpaceDragScrubsCursorWithoutConsumingOneShotShiftOrTriggeringTap() {
        val editor = FakeEditor()
        val platform = FakePlatform()
        val session = Fixtures.session("english", editor, platform)
        val space = session.activeGroup.keys.single { it.buttonId == "space" }
        val face = session.face(space)
        assertTrue(Trigger.DRAG_STEP_LEFT in face.bindings && Trigger.DRAG_STEP_RIGHT in face.bindings)

        // Arm one-shot Shift, then scrub Space: Shift must stay upper, no space committed, no IME switch.
        session.tap("⇧")
        assertEquals("upper", session.state.values["case"])
        val gesture = GestureRecognizer()
        gesture.down(space, face.bindings.keys, space.timing, 100f, 50f, 0, face.stepDistancesDp)
        val left = gesture.move(74f, 50f) as GestureRecognizer.Output.DragSteps
        assertEquals(Trigger.DRAG_STEP_LEFT, left.trigger)
        repeat(left.count) { assertTrue(session.trigger(space, left.trigger)) }
        val right = gesture.move(88f, 50f) as GestureRecognizer.Output.DragSteps
        assertEquals(Trigger.DRAG_STEP_RIGHT, right.trigger)
        repeat(right.count) { assertTrue(session.trigger(space, right.trigger)) }
        assertEquals(GestureRecognizer.Output.None, gesture.up(88f, 50f, 200, true))
        assertEquals(listOf(CursorDirection.LEFT, CursorDirection.LEFT, CursorDirection.RIGHT), editor.moves)
        assertEquals("", editor.visible)
        assertEquals(0, platform.switched)
        assertEquals("cursor scrub does not consume one-shot Shift", "upper", session.state.values["case"])

        // Next letter still uses the armed one-shot Shift, quick tap on space commits " ", hold switches IME.
        session.type("A")
        assertEquals("A", editor.visible)
        val tapGesture = GestureRecognizer()
        tapGesture.down(space, face.bindings.keys, space.timing, 100f, 50f, 300, face.stepDistancesDp)
        val tapOut = tapGesture.up(102f, 50f, 340, true) as GestureRecognizer.Output.Fire
        assertEquals(Trigger.TAP, tapOut.trigger)
        assertTrue(session.trigger(space, tapOut.trigger))
        assertEquals("A ", editor.visible)

        val holdGesture = GestureRecognizer()
        holdGesture.down(space, face.bindings.keys, space.timing, 100f, 50f, 500, face.stepDistancesDp)
        val holdOut = holdGesture.tick(1000) as GestureRecognizer.Output.Fire
        assertEquals(Trigger.LONG_PRESS, holdOut.trigger)
        assertTrue(session.trigger(space, holdOut.trigger))
        assertEquals(1, platform.switched)
        assertEquals(listOf(CursorDirection.LEFT, CursorDirection.LEFT, CursorDirection.RIGHT), editor.moves)
    }
}
