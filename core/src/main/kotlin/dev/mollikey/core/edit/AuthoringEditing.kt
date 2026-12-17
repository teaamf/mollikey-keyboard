package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/** Where interaction timing is set: Keyboard → Group → Button, each sparse (D41). */
sealed class TimingTarget {
    data class OfKeyboard(val keyboardId: String) : TimingTarget()
    data class OfGroup(val groupId: String) : TimingTarget()
    data class OfButton(val buttonId: String) : TimingTarget()
}

/**
 * The last configuration that needed JSON for a practical keyboard (visual editor v1, D41):
 * - **Layout spacing and direction:** key gaps, edge padding and horizontal direction of a shared layout (every group
 *   using it changes; the editor shows that first). Direction is the keys' order, never text direction (D39).
 * - **Interaction timing:** long-press delay, double-tap window, swipe distance, touch slop and repeat speed, sparse at
 *   keyboard, group and key level (an accessibility setting for many motor needs).
 * - **Communication phrases** (payloads) and their **delivery policies**, so `DeliverCommunicationPayload` can be
 *   authored from nothing.
 */
object AuthoringEditing {
    // --- Layout spacing --------------------------------------------------------------------------------------------

    /** Gaps and padding in dp (0–64, VAL-012); a null gap follows the app's key spacing (D65). Shared: every group using [layoutId] changes. */
    fun setLayoutSpacing(ws: Workspace, layoutId: String, horizontalGap: Float?, verticalGap: Float?, padding: Float): Workspace {
        for ((name, v) in listOf("Gap between keys" to horizontalGap, "Gap between rows" to verticalGap, "Edge padding" to padding))
            if (v != null && v !in 0f..64f) throw Refusal("$name must be 0–64 dp")
        return updateLayout(ws, layoutId) { it.copy(horizontalGap = horizontalGap, verticalGap = verticalGap, padding = padding) }
    }

    /** The order keys run in a row (RTL: column 0 at the right). Never touches text direction. */
    fun setLayoutDirection(ws: Workspace, layoutId: String, direction: HorizontalDirection): Workspace =
        updateLayout(ws, layoutId) { it.copy(horizontalDirection = direction) }

    // --- Interaction timing ----------------------------------------------------------------------------------------

    /** Sparse timing for [target]: null fields inherit (key → group → keyboard → defaults); all-null removes it. */
    fun setTiming(ws: Workspace, target: TimingTarget, timing: InteractionTiming): Workspace {
        val t = timing.takeIf { it != InteractionTiming() }
        fun bad(v: Number?, r: ClosedFloatingPointRange<Double>) = v != null && v.toDouble() !in r
        if (bad(timing.longPressMs, 150.0..3000.0)) throw Refusal("Long-press delay must be 150–3000 ms")
        if (bad(timing.doubleTapMs, 0.0..1000.0)) throw Refusal("Double-tap window must be 0–1000 ms")
        if (bad(timing.swipeMinDp, 5.0..400.0)) throw Refusal("Swipe distance must be 5–400 dp")
        // The same ranges validation enforces (VAL-012), refused here with a reason the author can act on.
        if (bad(timing.touchSlopDp, 1.0..100.0)) throw Refusal("Touch slop must be 1–100 dp")
        if (bad(timing.repeatInitialDelayMs, 100.0..2000.0) || bad(timing.repeatIntervalMs, 20.0..1000.0))
            throw Refusal("Repeat delay must be 100–2000 ms and repeat speed 20–1000 ms")
        return when (target) {
            is TimingTarget.OfKeyboard -> { if (ws.keyboards.none { it.id == target.keyboardId }) throw Refusal("There is no keyboard '${target.keyboardId}'")
                ws.copy(keyboards = ws.keyboards.map { if (it.id == target.keyboardId) it.copy(interaction = t) else it }) }
            is TimingTarget.OfGroup -> { if (ws.groups.none { it.id == target.groupId }) throw Refusal("There is no group '${target.groupId}'")
                ws.copy(groups = ws.groups.map { if (it.id == target.groupId) it.copy(interaction = t) else it }) }
            is TimingTarget.OfButton -> { if (ws.buttons.none { it.id == target.buttonId }) throw Refusal("There is no key '${target.buttonId}'")
                ws.copy(buttons = ws.buttons.map { if (it.id == target.buttonId) it.copy(interaction = t) else it }) }
        }
    }

    // --- Communication phrases ------------------------------------------------------------------------------------

    /** A new phrase: what it says (text), shows (image) and plays (audio), and how it is delivered. */
    fun createPayload(ws: Workspace, text: String?, imageAssetId: String?, audioAssetId: String?, deliveryPolicyId: String?): Pair<Workspace, String> {
        val base = "phrase-" + slug(text ?: imageAssetId ?: audioAssetId ?: "new")
        val id = freeId(base, ws.payloads.map { it.id })
        return ws.copy(payloads = ws.payloads + CommunicationPayload(id, clean(text), clean(imageAssetId), clean(audioAssetId), clean(deliveryPolicyId))) to id
    }

    /** Shared: every key delivering this phrase changes. References are checked by validation (types, existence). */
    fun setPayload(ws: Workspace, id: String, text: String?, imageAssetId: String?, audioAssetId: String?, deliveryPolicyId: String?): Workspace {
        if (ws.payloads.none { it.id == id }) throw Refusal("There is no phrase '$id'")
        return ws.copy(payloads = ws.payloads.map { if (it.id == id) it.copy(text = clean(text), imageAssetId = clean(imageAssetId), audioAssetId = clean(audioAssetId), deliveryPolicyId = clean(deliveryPolicyId)) else it })
    }

    /** A new delivery policy: which of the phrase's parts are delivered, and how. */
    fun createDeliveryPolicy(ws: Workspace, playAudio: Boolean, speakText: Boolean, commitText: Boolean, commitImage: Boolean,
                             commitAudio: Boolean = false, textIfMediaRefused: Boolean = false): Pair<Workspace, String> {
        if (!playAudio && !speakText && !commitText && !commitImage && !commitAudio) throw Refusal("A delivery policy must deliver something")
        val wanted = DeliveryPolicy("", playAudio, speakText, commitText, commitImage, commitAudio, textIfMediaRefused)
        // The same choices are one shared policy, not a new one per key.
        ws.deliveryPolicies.firstOrNull { it.copy(id = "") == wanted }?.let { return ws to it.id }
        val name = listOfNotNull("play".takeIf { playAudio }, "speak".takeIf { speakText }, "type".takeIf { commitText }, "image".takeIf { commitImage },
            "audio".takeIf { commitAudio }, "or-words".takeIf { textIfMediaRefused }).joinToString("-")
        val id = freeId("deliver-$name", ws.deliveryPolicies.map { it.id })
        return ws.copy(deliveryPolicies = ws.deliveryPolicies + wanted.copy(id = id)) to id
    }

    fun setDeliveryPolicy(ws: Workspace, policyId: String, playAudio: Boolean, speakText: Boolean, commitText: Boolean,
                          commitImage: Boolean, commitAudio: Boolean = false, textIfMediaRefused: Boolean = false): Workspace {
        if (ws.deliveryPolicies.none { it.id == policyId }) throw Refusal("There is no delivery policy '$policyId'")
        if (ObjectRef(Kind.DELIVERY_POLICY, policyId) in Packs.owned(ws)) throw Refusal("That delivery policy comes from an installed pack.")
        if (!playAudio && !speakText && !commitText && !commitImage && !commitAudio) throw Refusal("A delivery policy must deliver something")
        return ws.copy(deliveryPolicies = ws.deliveryPolicies.map {
            if (it.id == policyId) DeliveryPolicy(policyId, playAudio, speakText, commitText, commitImage, commitAudio, textIfMediaRefused) else it
        })
    }

    fun deleteDeliveryPolicy(ws: Workspace, policyId: String): Workspace {
        if (ws.deliveryPolicies.none { it.id == policyId }) throw Refusal("There is no delivery policy '$policyId'")
        if (ObjectRef(Kind.DELIVERY_POLICY, policyId) in Packs.owned(ws)) throw Refusal("That delivery policy comes from an installed pack.")
        val users = ws.payloads.filter { it.deliveryPolicyId == policyId }
        if (users.isNotEmpty()) {
            val sample = users.take(2).joinToString(", ") { "“${it.text ?: it.id}”" }
            throw Refusal("Used by $sample. Change or clear those phrases’ delivery first.")
        }
        return ws.copy(deliveryPolicies = ws.deliveryPolicies.filter { it.id != policyId })
    }

    fun payloadUsers(ws: Workspace, id: String) = ws.effects.filterIsInstance<Effect.DeliverCommunicationPayload>().filter { it.payloadId == id }.map { it.id }

    // --- helpers -------------------------------------------------------------------------------------------------------

    private fun clean(s: String?) = s?.takeIf { it.isNotBlank() }
    private fun updateLayout(ws: Workspace, id: String, change: (Layout) -> Layout): Workspace {
        if (ws.layouts.none { it.id == id }) throw Refusal("There is no layout '$id'")
        return ws.copy(layouts = ws.layouts.map { if (it.id == id) change(it) else it })
    }
    private fun slug(s: String) = s.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("").replace(Regex("-+"), "-").trim('-').ifEmpty { "new" }.take(40)
    private fun freeId(base: String, taken: List<String>) = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
}
