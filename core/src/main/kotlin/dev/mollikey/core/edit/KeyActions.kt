package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/**
 * What a key does when tapped, in the words people use (D43, D44). Each choice maps onto the existing Effects, phrases
 * and delivery policies, so nothing here is a new kind of behaviour; it only names the everyday ones and builds the
 * objects they need in one step. Anything else stays expressible as [Other] (the full Effect forms).
 *
 * Sending and playing are different things (D44): **send** puts a picture or a recording into the app you are typing
 * in, as a message attachment; **play out loud** sounds a recording on the phone for people nearby. Press feedback (a
 * click on every key) is neither; it lives in Feedback.
 */
sealed class KeyAction {
    data class TypeText(val text: String) : KeyAction()
    data object Delete : KeyAction()
    data object Space : KeyAction()
    data object NewLine : KeyAction()
    data object Enter : KeyAction()
    data object SendMessage : KeyAction()
    data class GoTo(val groupId: String?) : KeyAction()
    /** Send a picture into the app; [fallbackText], when not blank, is typed if the app can't take pictures. */
    data class SendPicture(val assetId: String?, val fallbackText: String = "") : KeyAction()
    /** Send a recording into the app; [fallbackText], when not blank, is typed if the app can't take recordings. */
    /** D73: [playHere] also plays the recording on this phone as it is sent (the delivery policy's playAudio). */
    data class SendRecording(val assetId: String?, val fallbackText: String = "", val playHere: Boolean = false) : KeyAction()
    /** Play a recording out loud on the phone. */
    data class PlayAloud(val assetId: String?) : KeyAction()
    /** Say words out loud with the phone's voice. */
    data class SayAloud(val text: String) : KeyAction()
    data object Nothing : KeyAction()
    data class Other(val effect: Effect?) : KeyAction()

    /** Complete enough to save. */
    val ready: Boolean get() = when (this) {
        is TypeText -> text.isNotEmpty()
        is GoTo -> groupId != null
        is SendPicture -> assetId != null
        is SendRecording -> assetId != null
        is PlayAloud -> assetId != null
        is SayAloud -> text.isNotBlank()
        is Other -> effect != null
        else -> true
    }

    /** One phrase, for lists and summaries. */
    fun describe(ws: Workspace): String {
        fun asset(id: String?) = ws.assets.firstOrNull { it.id == id }?.let { "“${it.name ?: it.id.replace('-', ' ').replaceFirstChar { c -> c.uppercase() }}”" } ?: "a file"
        fun or(t: String) = if (t.isBlank()) "" else ", or types “$t” if the app can't take it"
        return when (this) {
            is TypeText -> "Types “$text”"
            Delete -> "Deletes"
            Space -> "Types a space"
            NewLine -> "Inserts a new line"
            Enter -> "Uses the app's field action, or a new line"
            SendMessage -> "Asks the app to send the message"
            is GoTo -> "Goes to " + (groupId?.let { g -> ws.groups.firstOrNull { it.id == g }?.name ?: g } ?: "another group")
            is SendPicture -> "Sends the picture ${asset(assetId)}" + or(fallbackText)
            is SendRecording -> "Sends the recording ${asset(assetId)}" + (if (playHere) " and plays it here" else "") + or(fallbackText)
            is PlayAloud -> "Plays ${asset(assetId)} out loud"
            is SayAloud -> "Says “$text” out loud"
            Nothing -> "Does nothing yet"
            is Other -> effect?.let {
                Describe.effect(it, { id -> ws.groups.firstOrNull { g -> g.id == id }?.name ?: id }, { id -> ws.keyboards.firstOrNull { k -> k.id == id }?.name ?: id })
            } ?: "Does nothing yet"
        }
    }

    companion object {
        /** The everyday reading of an existing tap action; anything else is [Other]. */
        fun of(ws: Workspace, e: Effect?): KeyAction = when (e) {
            null -> Nothing
            is Effect.CommitText -> when (e.text) {
                " " -> Space
                "\n" -> NewLine
                else -> TypeText(e.text)
            }
            is Effect.DeleteBackward -> Delete
            is Effect.EditorAction -> when (e.action) {
                EditorActionKind.ENTER -> Enter
                EditorActionKind.SEND -> SendMessage
                else -> Other(e)
            }
            is Effect.Navigate -> GoTo(e.groupId)
            is Effect.DeliverAsset -> when (ws.assets.firstOrNull { it.id == e.assetId }?.type) {
                AssetType.AUDIO -> PlayAloud(e.assetId)
                AssetType.IMAGE, AssetType.ICON -> SendPicture(e.assetId)
                null -> Other(e)
            }
            is Effect.DeliverCommunicationPayload -> {
                val p = ws.payloads.firstOrNull { it.id == e.payloadId }
                val pol = p?.deliveryPolicyId?.let { id -> ws.deliveryPolicies.firstOrNull { it.id == id } }
                val fallback = if (pol?.textIfMediaRefused == true) p.text.orEmpty() else ""
                when {
                    p == null || pol == null -> Other(e)
                    pol == only(pol, commitAudio = true, playAudio = pol.playAudio) && p.audioAssetId != null -> SendRecording(p.audioAssetId, fallback, pol.playAudio)
                    pol == only(pol, commitImage = true) && p.imageAssetId != null -> SendPicture(p.imageAssetId, fallback)
                    pol == only(pol, speakText = true) && !p.text.isNullOrEmpty() && p.audioAssetId == null && p.imageAssetId == null -> SayAloud(p.text)
                    else -> Other(e)
                }
            }
            else -> Other(e)
        }

        /** [pol] with exactly the given delivery set (the fallback flag kept), to recognise the everyday shapes. */
        private fun only(pol: DeliveryPolicy, commitAudio: Boolean = false, commitImage: Boolean = false, speakText: Boolean = false, playAudio: Boolean = false) =
            DeliveryPolicy(pol.id, playAudio = playAudio, speakText = speakText, commitText = false, commitImage = commitImage,
                commitAudio = commitAudio, textIfMediaRefused = pol.textIfMediaRefused)

        /** The Effect for [action], with any phrase and delivery policy it needs added to [ws] (reusing identical ones). */
        fun build(ws: Workspace, action: KeyAction): Pair<Workspace, Effect?> = when (action) {
            is TypeText -> ws to Effect.CommitText("", action.text)
            Delete -> ws to Effect.DeleteBackward("")
            Space -> ws to Effect.CommitText("", " ")
            NewLine -> ws to Effect.CommitText("", "\n")
            Enter -> ws to Effect.EditorAction("", EditorActionKind.ENTER)
            SendMessage -> ws to Effect.EditorAction("", EditorActionKind.SEND)
            is GoTo -> ws to Effect.Navigate("", action.groupId ?: throw Refusal("Choose the group it goes to"))
            is PlayAloud -> ws to Effect.DeliverAsset("", action.assetId ?: throw Refusal("Choose a recording"))
            is SendPicture -> {
                val id = action.assetId ?: throw Refusal("Choose a picture")
                if (action.fallbackText.isBlank()) ws to Effect.DeliverAsset("", id)
                else phrase(ws, text = action.fallbackText, image = id, commitImage = true, fallback = true)
            }
            is SendRecording -> phrase(ws, text = action.fallbackText.ifBlank { null }, audio = action.assetId ?: throw Refusal("Choose a recording"),
                commitAudio = true, fallback = action.fallbackText.isNotBlank(), playAudio = action.playHere)
            is SayAloud -> phrase(ws, text = action.text.ifBlank { throw Refusal("Write what it says") }, speak = true)
            Nothing -> ws to null
            is Other -> ws to action.effect
        }

        private fun phrase(ws: Workspace, text: String? = null, image: String? = null, audio: String? = null,
                           commitImage: Boolean = false, commitAudio: Boolean = false, speak: Boolean = false, fallback: Boolean = false,
                           playAudio: Boolean = false): Pair<Workspace, Effect> {
            val (w1, policyId) = AuthoringEditing.createDeliveryPolicy(ws, playAudio = playAudio, speakText = speak, commitText = false, commitImage = commitImage,
                commitAudio = commitAudio, textIfMediaRefused = fallback)
            val existing = w1.payloads.firstOrNull { it.text == text && it.imageAssetId == image && it.audioAssetId == audio && it.deliveryPolicyId == policyId }
            val (w2, payloadId) = existing?.let { w1 to it.id } ?: AuthoringEditing.createPayload(w1, text, image, audio, policyId)
            return w2 to Effect.DeliverCommunicationPayload("", payloadId)
        }

        /** Make [buttonId]'s tap do [action] (nothing, for [Nothing]). */
        fun setTap(ws: Workspace, buttonId: String, action: KeyAction): Workspace {
            val (w, effect) = build(ws, action)
            return Editing.setInteractionBinding(w, buttonId, Trigger.TAP, effect)
        }
    }
}
