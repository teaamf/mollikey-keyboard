package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.edit.CreationFlows
import dev.mollikey.core.edit.CreationFlows.GroupChoice
import dev.mollikey.core.edit.CreationFlows.KeyChoice
import dev.mollikey.core.edit.KeyAction
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Test

/**
 * D44: a key can send a recording (or a picture) into the app, as a message attachment; if the app refuses it, the
 * words the author chose are typed instead, and only then. Sending is not playing: playing out loud is its own choice.
 */
class MediaKeysTest {
    private val voice = Asset("voice", AssetType.AUDIO, "audio/ogg", "user/v.ogg", "Hello voice", sha256 = "a".repeat(64), size = 10)
    private val photo = Asset("photo", AssetType.IMAGE, "image/png", "user/p.png", "Cat", sha256 = "b".repeat(64), size = 10)
    private val base = Templates.workspace().let { it.copy(assets = it.assets + voice + photo) }

    /** A platform whose field accepts the given MIME types for sent media. */
    private class Field(private val accepts: Set<String>) : FakePlatform() {
        val sent = mutableListOf<String>()
        override fun commitMedia(asset: Asset) = (asset.mimeType in accepts).also { if (it) sent += asset.id }
    }

    /** A one-key keyboard whose key does [action]; returns the session and what the field and platform saw. */
    private fun press(action: KeyAction, accepts: Set<String>): Triple<FakeEditor, Field, Workspace> {
        val (ws, kid) = CreationFlows.newKeyboard(base, "Test", GroupChoice.New("Main", 1, 1, KeyChoice.New("k", action)))
        val bundle = (Compiler.compile(ws) as? CompileResult.Ok ?: error((Compiler.compile(ws) as CompileResult.Rejected).report.errors.toString())).bundle
        val editor = FakeEditor(); val field = Field(accepts)
        KeyboardSession(bundle, kid, editor, field).tap("k")
        return Triple(editor, field, ws)
    }

    @Test fun aRecordingIsSentIntoAnAppThatTakesIt() {
        val (editor, field, _) = press(KeyAction.SendRecording("voice", "hello"), accepts = setOf("audio/ogg"))
        assertEquals(listOf("voice"), field.sent)
        assertEquals("nothing typed when the recording went through", "", editor.visible)
        assertTrue("not played out loud: sending is not playing", field.played.isEmpty())
    }

    @Test fun whenTheAppRefusesTheRecordingTheChosenWordsAreTyped() {
        val (editor, field, _) = press(KeyAction.SendRecording("voice", "hello"), accepts = setOf("image/png"))
        assertTrue(field.sent.isEmpty())
        assertEquals("hello", editor.visible)
        assertTrue("the person is told why: ${field.notices}", field.notices.any { "typed its words instead" in it })
    }

    @Test fun withoutFallbackWordsARefusedRecordingTypesNothingAndSaysSo() {
        val (editor, field, _) = press(KeyAction.SendRecording("voice"), accepts = emptySet())
        assertEquals("", editor.visible)
        assertTrue(field.notices.any { "recording" in it })
    }

    @Test fun aPictureWithFallbackWordsWorksTheSameWay() {
        val (sent, f1, _) = press(KeyAction.SendPicture("photo", "cat"), accepts = setOf("image/png"))
        assertEquals(listOf("photo"), f1.sent); assertEquals("", sent.visible)
        val (refused, _, _) = press(KeyAction.SendPicture("photo", "cat"), accepts = emptySet())
        assertEquals("cat", refused.visible)
    }

    @Test fun playingOutLoudIsItsOwnChoice() {
        val (editor, field, _) = press(KeyAction.PlayAloud("voice"), accepts = setOf("audio/ogg"))
        assertEquals(listOf("voice"), field.played); assertTrue(field.sent.isEmpty()); assertEquals("", editor.visible)
    }

    @Test fun everyEverydayChoiceReadsBackAsItself() {
        val choices = listOf(KeyAction.TypeText("hi"), KeyAction.Delete, KeyAction.Space, KeyAction.NewLine, KeyAction.Enter,
            KeyAction.SendMessage, KeyAction.GoTo(base.groups.first().id),
            KeyAction.SendPicture("photo"), KeyAction.SendPicture("photo", "cat"), KeyAction.SendRecording("voice"), KeyAction.SendRecording("voice", "hello"),
            KeyAction.PlayAloud("voice"), KeyAction.SayAloud("good morning"))
        for (c in choices) {
            val (ws, effect) = KeyAction.build(base, c)
            val stored = ws.effects + listOfNotNull(effect)
            assertEquals("$c", c, KeyAction.of(ws.copy(effects = stored), effect))
        }
    }

    @Test fun identicalChoicesShareOnePolicyAndPhrase() {
        val (w1, _) = KeyAction.build(base, KeyAction.SendRecording("voice", "hello"))
        val (w2, _) = KeyAction.build(w1, KeyAction.SendRecording("voice", "hello"))
        assertEquals(w1.deliveryPolicies, w2.deliveryPolicies); assertEquals(w1.payloads, w2.payloads)
    }

    @Test fun aFallbackNeedsWordsAndAFileToFallBackFrom() {
        val pol = DeliveryPolicy("p", commitAudio = true, textIfMediaRefused = true)
        val ws = base.copy(deliveryPolicies = base.deliveryPolicies + pol + DeliveryPolicy("q", speakText = true, textIfMediaRefused = true),
            payloads = base.payloads + CommunicationPayload("x", audioAssetId = "voice", deliveryPolicyId = "p"))
        val rules = Validator.validate(ws).errors.filter { it.rule == "VAL-029" }.map { it.where }
        assertTrue("payload without words: $rules", rules.any { "payload 'x'" in it })
        assertTrue("policy with nothing to refuse: $rules", rules.any { "delivery policy 'q'" in it })
    }
}
