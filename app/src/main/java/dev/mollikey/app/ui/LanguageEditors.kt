package dev.mollikey.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mollikey.core.edit.LanguageUsage
import dev.mollikey.core.language.InputMethodEngine
import dev.mollikey.core.model.InputMethodKind
import dev.mollikey.core.model.LanguageProfile
import dev.mollikey.core.model.TextDirection
import dev.mollikey.core.model.Workspace

/*
 * Language editors (Language slice, D39). Language, writing system, layout and input method stay independent: these
 * editors choose and edit language profiles and writing systems only. Nothing here touches keys, groups or layouts,
 * and changing the input method never rewrites what a key sends; validation explains incompatible pairings.
 */

internal fun inputMethodName(m: InputMethodKind) = InputMethodEngine.displayName(m)

private fun profileLabel(ws: Workspace, p: LanguageProfile): String {
    val scripts = p.writingSystemIds.mapNotNull { id -> ws.writingSystems.firstOrNull { it.id == id }?.let { it.name ?: it.id } }
    return "${p.name ?: p.id} (${p.language}) · ${scripts.joinToString(", ").ifEmpty { "no writing system" }} · ${inputMethodName(p.inputMethod)}"
}

internal fun describeLanguageUsage(u: LanguageUsage?): String {
    if (u == null) return "counting uses…"
    val parts = listOfNotNull(
        u.keyboardsDirect.size.takeIf { it > 0 }?.let { "starts $it keyboard${if (it == 1) "" else "s"}" },
        u.switchEffects.size.takeIf { it > 0 }?.let { "$it switch action${if (it == 1) "" else "s"}" })
    return (if (parts.isEmpty()) "Not used yet" else "Used: " + parts.joinToString(", ")) + "; reaches ${u.keyboards.size} keyboard${if (u.keyboards.size == 1) "" else "s"}"
}

/** A keyboard's starting language: a shared profile reference with the three distinct edits. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanguageReference(
    ws: Workspace, current: String?, usage: LanguageUsage?, onChoose: (String?) -> Unit, onEditShared: (String) -> Unit,
    onDetach: () -> Unit, onCreateAndUse: (name: String, tag: String) -> Unit, isReadOnly: (String) -> Boolean = { false },
) {
    Text("Language", style = MaterialTheme.typography.titleSmall)
    val p = current?.let { id -> ws.languageProfiles.firstOrNull { it.id == id } }
    if (p != null) {
        Text(profileLabel(ws, p), style = MaterialTheme.typography.bodyMedium)
        Text(describeLanguageUsage(usage), style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!isReadOnly(p.id)) OutlinedButton(onClick = { onEditShared(p.id) }) { Text("Change this language…") }
            TextButton(onClick = onDetach) { Text(if (isReadOnly(p.id)) "Make a copy to change it" else "Make a separate copy") }
        }
    } else Text("None: keys type exactly what they show.", style = MaterialTheme.typography.bodySmall)
    Text("Use a different language", style = MaterialTheme.typography.labelMedium)
    var creating by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = current == null, onClick = { if (current != null) onChoose(null) }, label = { Text("None") })
        ws.languageProfiles.forEach { lp -> FilterChip(selected = current == lp.id, onClick = { if (current != lp.id) onChoose(lp.id) }, label = { Text(languageTitle(lp)) }) }
        AssistChip(onClick = { creating = true }, label = { Text("New language…") })
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        var tag by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { creating = false }, title = { Text("New language") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(tag, { tag = it }, label = { Text("Language code (for example en, zh-Hans, ar)") }, singleLine = true)
                Info("It starts with no writing system and direct input; set those next.")
            } },
            confirmButton = { TextButton(enabled = name.isNotBlank() && tag.isNotBlank(), onClick = { creating = false; onCreateAndUse(name.trim(), tag.trim()) }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Cancel") } })
    }
}

/**
 * "Change this language": the language tag, the writing systems in order (the first decides text direction,
 * which is not the layout's direction) and the input method engine. Each change is one command, applied at once.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanguageProfileDialog(
    ws: Workspace, profileId: String, usage: LanguageUsage?, lastResult: String?, onDismiss: () -> Unit,
    onRename: (String) -> Unit, onTag: (String) -> Unit, onWritingSystems: (List<String>) -> Unit, onInputMethod: (InputMethodKind) -> Unit,
    onRules: (List<dev.mollikey.core.model.TextRule>) -> Unit = {},
    onNewWritingSystem: (name: String, script: String, direction: TextDirection) -> Unit, onDirection: (String, TextDirection) -> Unit,
) {
    val p = ws.languageProfiles.firstOrNull { it.id == profileId } ?: return
    var name by remember(profileId) { mutableStateOf(p.name ?: "") }
    var tag by remember(profileId, p.language) { mutableStateOf(p.language) }
    var newScript by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        // The outcome of the last change sits in the fixed title area: the screen's own message is hidden behind this
        // dialog, and a message inside the scrolling body could be out of view.
        title = { Column {
            Text("Language “${p.name ?: p.id}”")
            lastResult?.takeIf { it.isNotEmpty() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium,
                    color = if (it.startsWith("Not applied") || it.startsWith("There is no") || "isn't" in it) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(describeLanguageUsage(usage) + ". Changes apply everywhere it is used.", style = MaterialTheme.typography.bodyMedium)

                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton(enabled = name.isNotBlank() && name != p.name, onClick = { onRename(name) }) { Text("Rename") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(tag, { tag = it }, label = { Text("Language code") }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton(enabled = tag.isNotBlank() && tag != p.language, onClick = { onTag(tag) }) { Text("Set") }
                }

                Text("Writing systems", style = MaterialTheme.typography.titleSmall)
                val first = p.writingSystemIds.firstOrNull()?.let { id -> ws.writingSystems.firstOrNull { it.id == id } }
                Text("Text direction: " + (first?.textDirection?.name ?: "automatic") + " (from the first writing system). The keys' layout direction is separate.",
                    style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ws.writingSystems.forEach { w ->
                        val i = p.writingSystemIds.indexOf(w.id)
                        FilterChip(selected = i >= 0, label = { Text((if (i >= 0) "${i + 1}. " else "") + "${readable(w.name, w.id)} (${if (w.textDirection.name == "RTL") "right to left" else "left to right"})") },
                            onClick = { onWritingSystems(if (i >= 0) p.writingSystemIds - w.id else p.writingSystemIds + w.id) })
                    }
                    AssistChip(onClick = { newScript = true }, label = { Text("New writing system…") })
                }
                first?.let { w ->
                    Text("Direction of '${w.name ?: w.id}' (shared by every profile using it)", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextDirection.entries.forEach { d -> FilterChip(selected = w.textDirection == d, onClick = { if (w.textDirection != d) onDirection(w.id, d) }, label = { Text(d.name) }) }
                    }
                }

                Text("Input method", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    InputMethodKind.entries.forEach { m -> FilterChip(selected = p.inputMethod == m, onClick = { if (p.inputMethod != m) onInputMethod(m) }, label = { Text(inputMethodName(m)) }) }
                }
                Text(InputMethodEngine.describe(p.inputMethod) + if (p.inputMethod == InputMethodKind.RULES) "" else " No additional settings.", style = MaterialTheme.typography.bodySmall)
                // D53: the rules are the input method, as lines "letters = text"; any script, an invented one too.
                if (p.inputMethod == InputMethodKind.RULES) {
                    var rules by remember(p.id, p.rules) { mutableStateOf(dev.mollikey.core.language.RuleInput.format(p.rules)) }
                    val (parsed, bad) = dev.mollikey.core.language.RuleInput.parse(rules)
                    OutlinedTextField(rules, { rules = it }, label = { Text("Rules") }, placeholder = { Text("sh = ʃ") },
                        minLines = 4, modifier = Modifier.fillMaxWidth(),
                        supportingText = { Text(if (bad.isNotEmpty()) "Line ${bad.joinToString()} needs letters before =" else "${parsed.size} rules") },
                        isError = bad.isNotEmpty())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = bad.isEmpty() && parsed != p.rules, onClick = { onRules(parsed) }) { Text("Save rules") }
                        Info("One rule per line: the letters you type, =, then what they write. The longest match wins (sh before s). Lines starting with # are notes.", "Rules")
                    }
                }
                Info("Changing it never changes what keys send; if this keyboard's keys don't suit it, saving explains why.")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
    if (newScript) {
        var wName by remember { mutableStateOf("") }
        var script by remember { mutableStateOf("") }
        var dir by remember { mutableStateOf(TextDirection.LTR) }
        AlertDialog(onDismissRequest = { newScript = false }, title = { Text("New writing system") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(wName, { wName = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(script, { script = it }, label = { Text("Script code (4 letters, for example Hebr)") }, singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextDirection.entries.forEach { d -> FilterChip(selected = dir == d, onClick = { dir = d }, label = { Text(d.name) }) }
                }
                Info("A writing system has no keys or layout; it only says how its text runs.")
            } },
            confirmButton = { TextButton(enabled = wName.isNotBlank() && script.isNotBlank(), onClick = { newScript = false; onNewWritingSystem(wName.trim(), script.trim(), dir) }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { newScript = false }) { Text("Cancel") } })
    }
}
