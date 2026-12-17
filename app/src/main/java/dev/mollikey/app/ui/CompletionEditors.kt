package dev.mollikey.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.mollikey.core.model.AssetType
import dev.mollikey.core.model.CommunicationPayload
import dev.mollikey.core.model.DeliveryPolicy
import dev.mollikey.core.model.HorizontalDirection
import dev.mollikey.core.model.InteractionTiming
import dev.mollikey.core.model.Layout
import dev.mollikey.core.model.Workspace

/*
 * Visual editor v1 completion (D41): the last configuration a practical keyboard needed JSON for. Layout spacing and
 * direction, interaction timing at keyboard, group and key level, and communication phrases with their delivery.
 */

/** Gaps, edge padding and key order of a layout. Shared: [usedBy] groups change, shown before the edit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayoutSpacingDialog(layout: Layout, usedBy: Int, onDismiss: () -> Unit, onSave: (Float?, Float?, Float, HorizontalDirection) -> Unit) {
    var h by remember { mutableStateOf<Float?>(layout.horizontalGap) }
    var v by remember { mutableStateOf<Float?>(layout.verticalGap) }
    var p by remember { mutableStateOf<Float?>(layout.padding) }
    var dir by remember { mutableStateOf(layout.horizontalDirection) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Spacing and direction") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (usedBy > 1) Text("This layout is used by $usedBy groups; all of them change.", style = MaterialTheme.typography.bodyMedium)
            NumberField("Gap between keys (dp, 0–64)", h) { h = it }
            NumberField("Gap between rows (dp, 0–64)", v) { v = it }
            Info("Leave a gap empty to use the app's key spacing (Settings).")
            NumberField("Edge padding (dp, 0–64)", p) { p = it }
            Text("Key order in a row", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = dir == HorizontalDirection.LTR, onClick = { dir = HorizontalDirection.LTR }, label = { Text("Left to right") })
                FilterChip(selected = dir == HorizontalDirection.RTL, onClick = { dir = HorizontalDirection.RTL }, label = { Text("Right to left") })
            }
            Info("This is the keys' order only; the direction of typed text comes from the language's writing system.")
        } },
        confirmButton = { TextButton(enabled = p != null, onClick = { onSave(h, v, p!!, dir) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** Sparse interaction timing: every field optional; empty means "inherit" (key → group → keyboard → defaults). */
@Composable
internal fun TimingDialog(title: String, current: InteractionTiming?, inheritedFrom: String, onDismiss: () -> Unit, onSave: (InteractionTiming) -> Unit) {
    var t by remember(title, current) { mutableStateOf(current ?: InteractionTiming()) }
    val bad = remember(title, current) { mutableStateMapOf<String, Boolean>() }
    val hasBad = bad.values.any { it }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Info("Leave a field empty to inherit it from $inheritedFrom.")
            NumberField("Long-press delay (ms, 150–3000)", t.longPressMs?.toFloat(), range = 150f..3000f, integerOnly = true, resetKey = current, onBadChange = { bad["lp"] = it }) { t = t.copy(longPressMs = it?.toLong()) }
            NumberField("Double-tap window (ms, 0–1000)", t.doubleTapMs?.toFloat(), range = 0f..1000f, integerOnly = true, resetKey = current, onBadChange = { bad["dt"] = it }) { t = t.copy(doubleTapMs = it?.toLong()) }
            NumberField("Swipe distance (dp, 5–400)", t.swipeMinDp, range = 5f..400f, resetKey = current, onBadChange = { bad["sw"] = it }) { t = t.copy(swipeMinDp = it) }
            NumberField("Touch slop (dp, 1–100)", t.touchSlopDp, range = 1f..100f, resetKey = current, onBadChange = { bad["ts"] = it }) { t = t.copy(touchSlopDp = it) }
            NumberField("Repeat delay (ms, 100–2000)", t.repeatInitialDelayMs?.toFloat(), range = 100f..2000f, integerOnly = true, resetKey = current, onBadChange = { bad["rd"] = it }) { t = t.copy(repeatInitialDelayMs = it?.toLong()) }
            NumberField("Repeat speed (ms per repeat, 20–1000)", t.repeatIntervalMs?.toFloat(), range = 20f..1000f, integerOnly = true, resetKey = current, onBadChange = { bad["ri"] = it }) { t = t.copy(repeatIntervalMs = it?.toLong()) }
        } },
        confirmButton = { TextButton(enabled = !hasBad, onClick = { onSave(t) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

private fun describePolicy(p: DeliveryPolicy) = listOfNotNull("plays its sound".takeIf { p.playAudio }, "speaks its text".takeIf { p.speakText },
    "types its text".takeIf { p.commitText }, "inserts its image".takeIf { p.commitImage }, "inserts audio".takeIf { p.commitAudio },
    "types if media refused".takeIf { p.textIfMediaRefused }).joinToString(", ").ifEmpty { "nothing" }

/** Phrases (communication payloads): text, picture, sound, and how they are delivered. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhrasesSection(ws: Workspace, a: Authoring) {
    val isReadOnly: (String) -> Boolean = { id -> a.readOnly.has(dev.mollikey.core.model.Kind.PAYLOAD, id) }
    Info("What a communication key delivers: its words, picture and sound, and whether it speaks, types or plays them.")
    var editing by remember { mutableStateOf<CommunicationPayload?>(null) }
    var creating by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { creating = true }) { Text("New phrase…") }
    ws.payloads.forEach { p ->
        val policy = p.deliveryPolicyId?.let { id -> ws.deliveryPolicies.firstOrNull { it.id == id } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.text ?: p.id, style = MaterialTheme.typography.titleSmall)
                Text(listOfNotNull(p.imageAssetId?.let { "picture" }, p.audioAssetId?.let { "sound" }).joinToString(" and ").ifEmpty { "text only" } +
                    " · " + (policy?.let(::describePolicy) ?: "no delivery chosen"), style = MaterialTheme.typography.bodySmall)
            }
            // Built-in phrases are examples (D46): copy one to change it.
            if (isReadOnly(p.id)) TextButton(onClick = { a.perform("Made your own copy of “${p.text ?: p.id}”.") { a.config.createPayload(p.text, p.imageAssetId, p.audioAssetId, p.deliveryPolicyId) } }) {
                Text("Make a copy")
            } else TextButton(onClick = { editing = p }) { Text("Edit…") }
        }
    }
    if (creating || editing != null) PhraseDialog(ws, editing, a, onDismiss = { creating = false; editing = null }) { text, img, snd, pol ->
        val target = editing; creating = false; editing = null
        if (target == null) a.perform("Phrase created.") { a.config.createPayload(text, img, snd, pol) }
        else a.perform("Phrase saved (every key delivering it changes).") { a.config.setPayload(target.id, text, img, snd, pol) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhraseDialog(
    ws: Workspace, current: CommunicationPayload?, a: Authoring,
    onDismiss: () -> Unit, onSave: (String?, String?, String?, String?) -> Unit,
) {
    var text by remember { mutableStateOf(current?.text ?: "") }
    var image by remember { mutableStateOf(current?.imageAssetId) }
    var sound by remember { mutableStateOf(current?.audioAssetId) }
    var policy by remember { mutableStateOf(current?.deliveryPolicyId) }
    var newPolicy by remember { mutableStateOf(false) }
    var editPolicy by remember { mutableStateOf<DeliveryPolicy?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (current == null) "New phrase" else "Edit phrase") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(text, { text = it }, label = { Text("Words") }, singleLine = true)
            Text("Picture", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = image == null, onClick = { image = null }, label = { Text("None") })
                ws.assets.filter { it.type != AssetType.AUDIO }.forEach { asset -> FilterChip(selected = image == asset.id, onClick = { image = asset.id }, label = { Text(assetTitle(asset)) }) }
            }
            Text("Sound", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = sound == null, onClick = { sound = null }, label = { Text("None") })
                ws.assets.filter { it.type == AssetType.AUDIO }.forEach { asset -> FilterChip(selected = sound == asset.id, onClick = { sound = asset.id }, label = { Text(assetTitle(asset)) }) }
            }
            Text("Delivery", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = policy == null, onClick = { policy = null }, label = { Text("None") })
                ws.deliveryPolicies.forEach { d -> FilterChip(selected = policy == d.id, onClick = { policy = d.id }, label = { Text(describePolicy(d)) }) }
                val selectedPolicy = policy?.let { pid -> ws.deliveryPolicies.firstOrNull { it.id == pid } }
                if (selectedPolicy != null && !a.readOnly.has(dev.mollikey.core.model.Kind.DELIVERY_POLICY, selectedPolicy.id)) {
                    AssistChip(onClick = { editPolicy = selectedPolicy }, label = { Text("Edit delivery…") })
                }
                AssistChip(onClick = { newPolicy = true }, label = { Text("New delivery…") })
            }
            if (current != null) Text("Every key that delivers this phrase changes.", style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { TextButton(enabled = text.isNotBlank() || image != null || sound != null, onClick = { onSave(text, image, sound, policy) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
    val policyTarget = if (newPolicy) DeliveryPolicy("", playAudio = false, speakText = true, commitText = false, commitImage = false) else editPolicy
    if (policyTarget != null) {
        val editing = editPolicy != null
        var play by remember(policyTarget) { mutableStateOf(policyTarget.playAudio) }
        var speak by remember(policyTarget) { mutableStateOf(policyTarget.speakText) }
        var type by remember(policyTarget) { mutableStateOf(policyTarget.commitText) }
        var img by remember(policyTarget) { mutableStateOf(policyTarget.commitImage) }
        var audio by remember(policyTarget) { mutableStateOf(policyTarget.commitAudio) }
        var fallback by remember(policyTarget) { mutableStateOf(policyTarget.textIfMediaRefused) }
        val valid = play || speak || type || img || audio
        AlertDialog(onDismissRequest = { newPolicy = false; editPolicy = null }, title = { Text(if (editing) "Edit delivery" else "New delivery") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                listOf(
                    Triple("Play its sound", play) { v: Boolean -> play = v },
                    Triple("Speak its words", speak) { v: Boolean -> speak = v },
                    Triple("Type its words", type) { v: Boolean -> type = v },
                    Triple("Insert its picture", img) { v: Boolean -> img = v },
                    Triple("Insert its audio", audio) { v: Boolean -> audio = v },
                    Triple("Type words if media refused", fallback) { v: Boolean -> fallback = v },
                ).forEach { (label, value, set) ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = value, role = Role.Checkbox, onValueChange = set),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { Checkbox(checked = value, onCheckedChange = null); Text(label, modifier = Modifier.padding(start = 8.dp)) }
                }
                if (editing) {
                    val usedCount = ws.payloads.count { it.deliveryPolicyId == policyTarget.id }
                    if (usedCount == 0) TextButton(onClick = {
                        val id = policyTarget.id
                        editPolicy = null
                        if (policy == id) policy = null
                        a.perform("Delivery deleted.") { a.config.deleteDeliveryPolicy(id) }
                    }) { Text("Delete delivery") }
                }
            } },
            confirmButton = { TextButton(enabled = valid, onClick = {
                val targetId = policyTarget.id
                newPolicy = false; editPolicy = null
                if (editing) a.perform("Delivery saved.") { a.config.setDeliveryPolicy(targetId, play, speak, type, img, audio, fallback) }
                else a.perform("Delivery created.", then = { res -> res.createdId?.let { policy = it } }) {
                    a.config.createDeliveryPolicy(play, speak, type, img, audio, fallback)
                }
            }) { Text(if (editing) "Save" else "Create") } },
            dismissButton = { TextButton(onClick = { newPolicy = false; editPolicy = null }) { Text("Cancel") } })
    }
}
