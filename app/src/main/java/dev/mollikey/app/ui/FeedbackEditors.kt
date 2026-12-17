package dev.mollikey.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mollikey.core.edit.FeedbackUsage
import dev.mollikey.core.model.AssetType
import dev.mollikey.core.model.FeedbackProfile
import dev.mollikey.core.model.HapticStrength
import dev.mollikey.core.model.SpokenFeedbackSource
import dev.mollikey.core.model.Workspace

/*
 * Shared feedback editors (Feedback slice, D38), the same pattern as styles (D37):
 *  - "Change these settings…" changes the FeedbackProfile for every user (usage shown first);
 *  - "Make a separate copy" gives one keyboard, group or key its own copy;
 *  - "Use different settings" changes the reference only.
 * Overrides (group, key) are sparse: each channel is either set here or inherited, and resets one at a time.
 */

/** "Used by 2 keyboards, 1 group and 3 keys, reaching 5 keyboards". */
internal fun describeFeedbackUsage(u: FeedbackUsage?): String {
    if (u == null) return "counting uses…"
    fun n(count: Int, one: String, many: String) = if (count == 0) null else "$count ${if (count == 1) one else many}"
    val parts = listOfNotNull(n(u.keyboardsDirect.size, "keyboard", "keyboards"), n(u.groups.size, "group", "groups"), n(u.buttons.size, "key", "keys"))
    if (parts.isEmpty()) return "Not used yet"
    val list = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    return "Used by $list, reaching ${u.keyboards.size} keyboard${if (u.keyboards.size == 1) "" else "s"}"
}

private fun feedbackName(ws: Workspace, id: String) = readable(ws.feedbackProfiles.firstOrNull { it.id == id }?.name, id)

/** One user's feedback profile reference: what it uses, where else that is used, and the distinct edits. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedbackReference(
    title: String, ws: Workspace, current: String?, usage: FeedbackUsage?, noneLabel: String,
    onChoose: (String?) -> Unit, onEditShared: (String) -> Unit, onDetach: () -> Unit, onCreateAndUse: (String) -> Unit,
    isReadOnly: (String) -> Boolean = { false },
) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    if (current != null) {
        Text("'${feedbackName(ws, current)}' · ${describeFeedbackUsage(usage)}" + if (isReadOnly(current)) " · from a pack" else "", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!isReadOnly(current)) OutlinedButton(onClick = { onEditShared(current) }) { Text("Change these settings…") }
            TextButton(onClick = onDetach) { Text(if (isReadOnly(current)) "Make a copy to change it" else "Make a separate copy") }
        }
    } else Text(noneLabel, style = MaterialTheme.typography.bodySmall)
    Text("Use different settings", style = MaterialTheme.typography.labelMedium)
    var naming by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = current == null, onClick = { if (current != null) onChoose(null) }, label = { Text("None") })
        ws.feedbackProfiles.forEach { p -> FilterChip(selected = current == p.id, onClick = { if (current != p.id) onChoose(p.id) }, label = { Text(readable(p.name, p.id)) }) }
        AssistChip(onClick = { naming = true }, label = { Text("New settings…") })
    }
    if (naming) NameDialog("New feedback settings", onDismiss = { naming = false }) { naming = false; onCreateAndUse(it) }
}

/**
 * The channels an override (or profile) sets, each with its own "Back to default". [effective] lines say what the
 * key does now and where it comes from, so an inherited value is never mistaken for a local one.
 */
@Composable
internal fun FeedbackOwnSettings(own: FeedbackProfile?, effectiveLines: List<String>, onReset: (FeedbackProfile?) -> Unit, onEdit: () -> Unit, editLabel: String) {
    effectiveLines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    val o = own ?: FeedbackProfile()
    val channels = listOfNotNull(
        if (o.pressHighlight != null) "Press highlight" to o.copy(pressHighlight = null) else null,
        if (o.haptic != null || o.hapticStrength != null) "Vibration" to o.copy(haptic = null, hapticStrength = null) else null,
        if (o.sound != null || o.soundAssetId != null || o.systemClick != null) "Sound" to o.copy(sound = null, soundAssetId = null, systemClick = null) else null,
        if (o.speak != null || o.spokenSource != null || o.speakText != null) "Speech" to o.copy(speak = null, spokenSource = null, speakText = null) else null,
    )
    channels.forEach { (name, without) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$name: set here", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { onReset(without.takeIf { it != FeedbackProfile() }) }) { Text("Back to default") }
        }
    }
    OutlinedButton(onClick = onEdit) { Text(editLabel) }
}

/** Every channel MolliKey executes, each set or left to inherit. Used for shared profiles and for overrides. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedbackSettingsDialog(
    title: String, ws: Workspace, current: FeedbackProfile, note: String?, confirmLabel: String,
    onDismiss: () -> Unit, onSave: (FeedbackProfile) -> Unit, onRename: ((String) -> Unit)? = null,
) {
    var f by remember(current) { mutableStateOf(current) }
    var name by remember(current.id) { mutableStateOf(current.name ?: "") }
    @Composable fun <T> Choice(label: String, value: T?, options: List<Pair<String, T>>, set: (T?) -> Unit) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = value == null, onClick = { set(null) }, label = { Text("Default") })
            options.forEach { (l, v) -> FilterChip(selected = value == v, onClick = { set(v) }, label = { Text(l) }) }
        }
    }
    val onOff = listOf("On" to true, "Off" to false)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (onRename != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton(enabled = name.isNotBlank() && name != current.name, onClick = { onRename(name) }) { Text("Rename") }
                }
                Info("All feedback happens when an enabled key is pressed, whatever its action then does.")
                Choice("Press highlight", f.pressHighlight, onOff) { f = f.copy(pressHighlight = it) }
                Choice("Vibration", f.haptic, onOff) { f = f.copy(haptic = it) }
                if (f.haptic != false) Choice("Vibration strength", f.hapticStrength,
                    HapticStrength.entries.map { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } to it }) { f = f.copy(hapticStrength = it) }
                Choice("Sound", f.sound, onOff) { f = f.copy(sound = it) }
                if (f.sound != false) {
                    // One choice with three kinds of answer: inherit, the system click (clears an inherited file), or a file.
                    Text("Sound played", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = f.soundAssetId == null && f.systemClick != true,
                            onClick = { f = f.copy(soundAssetId = null, systemClick = null) }, label = { Text("Default") })
                        FilterChip(selected = f.systemClick == true,
                            onClick = { f = f.copy(soundAssetId = null, systemClick = true) }, label = { Text("System click") })
                        ws.assets.filter { it.type == AssetType.AUDIO }.forEach { a ->
                            FilterChip(selected = f.soundAssetId == a.id, onClick = { f = f.copy(soundAssetId = a.id, systemClick = null) }, label = { Text(assetTitle(a)) })
                        }
                    }
                }
                Choice("Speak the key", f.speak, onOff) { f = f.copy(speak = it) }
                if (f.speak != false) {
                    Choice("What is spoken", f.spokenSource, listOf("Description" to SpokenFeedbackSource.DESCRIPTION,
                        "Label" to SpokenFeedbackSource.LABEL, "Custom words" to SpokenFeedbackSource.CUSTOM_TEXT)) { f = f.copy(spokenSource = it) }
                    if (f.spokenSource == SpokenFeedbackSource.CUSTOM_TEXT)
                        OutlinedTextField(f.speakText ?: "", { f = f.copy(speakText = it.ifEmpty { null }) }, label = { Text("Words to speak") }, singleLine = true)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(f) }) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
