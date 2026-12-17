package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.TimingTarget
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.semantics.EffectSemantics
import dev.mollikey.core.semantics.ParamType
import dev.mollikey.core.semantics.RefKind
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Visual editor v1 completion (D41): the last configuration a practical keyboard needed JSON for, and a coverage check
 * that every Effect type can be authored through the generated forms and round-trips to the model.
 */
class AuthoringCompletionTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun LocalConfigurationService.ws() = draft().workspace!!
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")

    /**
     * Every Effect type the model has can be built from form values alone (no JSON), and editing an existing Effect
     * shows values that rebuild exactly the same Effect. References get an existing object of the right kind.
     */
    @Test fun everyEffectTypeIsAuthorableThroughItsGeneratedFormAndRoundTrips() {
        val ws = Templates.workspace()
        fun existing(kind: RefKind): String = when (kind) {
            RefKind.STATE -> ws.states.first().id
            RefKind.GROUP -> ws.groups.first().id
            RefKind.KEYBOARD -> ws.keyboards.first().id
            RefKind.LANGUAGE_PROFILE -> ws.languageProfiles.first().id
            RefKind.ASSET -> ws.assets.first().id
            RefKind.PAYLOAD -> ws.payloads.first().id
        }
        val names = EffectSemantics.types.map { it.name }
        assertTrue("all Effect subclasses are offered: $names", names.size >= 20)
        for (t in EffectSemantics.types) {
            val values = t.params.associate { p ->
                p.field to when (val pt = p.type) {
                    is ParamType.Text -> "x"
                    is ParamType.Number -> "1"
                    is ParamType.Choice -> pt.values.last()
                    is ParamType.Ref -> existing(pt.kind)
                }
            }
            val e = EffectSemantics.build(t, values) ?: error("${t.name} can't be built from its form: $values")
            assertEquals("${t.name} round-trips through the form", e, EffectSemantics.build(t, EffectSemantics.values(e)))
            assertTrue("${t.name} has a title for authors", EffectSemantics.hasTitle(t.name))
        }
    }

    /** Layout spacing and direction are editable, shared by every group using the layout, and refused out of range. */
    @Test fun layoutSpacingAndDirectionAreAuthorable() {
        val s = svc()
        val layoutId = s.ws().groups.single { it.id == "latin" }.layoutId
        s.setLayoutSpacing(layoutId, 2f, 3f, 8f).ok()
        val g = s.draft().bundle!!.keyboard("english").groups.getValue("latin")
        assertEquals(Triple(2f, 3f, 8f), Triple(g.horizontalGap, g.verticalGap, g.padding))
        assertEquals(EditResult.Unavailable("Edge padding must be 0–64 dp"), s.setLayoutSpacing(layoutId, 2f, 3f, 99f))
        s.setLayoutDirection(layoutId, HorizontalDirection.RTL).ok()
        assertEquals(HorizontalDirection.RTL, s.draft().bundle!!.keyboard("english").groups.getValue("latin").direction)
        assertEquals("text direction is untouched (D39)", listOf("latin"), s.ws().languageProfiles.single { it.id == "en" }.writingSystemIds)
    }

    /** Timing is sparse at keyboard, group and key; the most specific wins and the rest inherit. */
    @Test fun interactionTimingIsAuthorableAtEveryLevel() {
        val s = svc()
        s.setInteractionTiming(TimingTarget.OfKeyboard("english"), InteractionTiming(longPressMs = 900)).ok()
        s.setInteractionTiming(TimingTarget.OfGroup("latin"), InteractionTiming(doubleTapMs = 400)).ok()
        s.setInteractionTiming(TimingTarget.OfButton("key-q"), InteractionTiming(longPressMs = 1200)).ok()
        val keys = s.draft().bundle!!.keyboard("english").groups.getValue("latin").keys
        val q = keys.first { it.buttonId == "key-q" }.timing; val w = keys.first { it.buttonId == "key-w" }.timing
        assertEquals(1200L to 400L, q.longPressMs to q.doubleTapMs)
        assertEquals(900L to 400L, w.longPressMs to w.doubleTapMs)
        assertEquals(EditResult.Unavailable("Long-press delay must be 150–3000 ms"), s.setInteractionTiming(TimingTarget.OfKeyboard("english"), InteractionTiming(longPressMs = 50)))
        s.setInteractionTiming(TimingTarget.OfButton("key-q"), InteractionTiming()).ok()
        assertNull("all-inherit removes the override", s.ws().buttons.single { it.id == "key-q" }.interaction)
    }

    /** A phrase and its delivery policy are authorable from nothing and delivered by a key. */
    @Test fun aCommunicationPhraseIsAuthorableFromNothing() {
        val s = svc()
        val policy = s.createDeliveryPolicy(playAudio = false, speakText = true, commitText = true, commitImage = false).ok().createdId!!
        val phrase = s.createPayload("Good morning", null, null, policy).ok().createdId!!
        s.setInteractionBinding("key-q", Trigger.LONG_PRESS, Effect.DeliverCommunicationPayload("", phrase)).ok()
        val editor = FakeEditor(); val platform = FakePlatform()
        val session = KeyboardSession(s.draft().bundle!!, "english", editor, platform)
        session.trigger(session.activeGroup.keys.first { it.buttonId == "key-q" }, Trigger.LONG_PRESS)
        assertEquals("Good morning", editor.visible)
        assertEquals(listOf("Good morning"), platform.spoken)
        assertEquals(EditResult.Unavailable("A delivery policy must deliver something"), s.createDeliveryPolicy(false, false, false, false))
        val bad = s.setPayload(phrase, "Hi", "audio-chime", null, policy)
        assertTrue("an image field refuses a sound asset", bad is EditResult.Rejected)
    }

    @Test fun deliveryPolicySupportsEditDeleteAndClearingOnPayload() {
        val s = svc()
        val policy = s.createDeliveryPolicy(playAudio = true, speakText = true, commitText = false, commitImage = false,
            commitAudio = true, textIfMediaRefused = true).ok().createdId!!
        val phrase = s.createPayload("Hello", null, "audio-chime", policy).ok().createdId!!

        // Referenced policy cannot be deleted.
        val blocked = (s.deleteDeliveryPolicy(policy) as EditResult.Unavailable).message
        assertTrue(blocked, "Used by" in blocked)

        // Updating policy flags persists.
        s.setDeliveryPolicy(policy, playAudio = false, speakText = true, commitText = true, commitImage = false,
            commitAudio = false, textIfMediaRefused = false).ok()
        val updated = s.ws().deliveryPolicies.single { it.id == policy }
        assertTrue(updated.speakText && updated.commitText && !updated.commitAudio && !updated.textIfMediaRefused)

        // Clearing policy to null (None) unlinks the payload and allows deletion.
        s.setPayload(phrase, "Hello", null, "audio-chime", null).ok()
        assertNull(s.ws().payloads.single { it.id == phrase }.deliveryPolicyId)
        s.deleteDeliveryPolicy(policy).ok()
        assertTrue(s.ws().deliveryPolicies.none { it.id == policy })
    }
}
