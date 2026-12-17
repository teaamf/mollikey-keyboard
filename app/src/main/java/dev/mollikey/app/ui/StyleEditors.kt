package dev.mollikey.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import dev.mollikey.core.edit.StyleEditing
import dev.mollikey.core.edit.StyleLook
import dev.mollikey.core.edit.StyleUsage
import dev.mollikey.core.edit.ThemeSlot
import dev.mollikey.core.model.StyleProfile
import dev.mollikey.core.model.StyleProperties
import dev.mollikey.core.model.Workspace

/*
 * Shared style editors (Theme/Style slice, D37). The wording keeps three different edits apart:
 *  - "Change this style…" changes the StyleProfile everywhere it is used (usage is shown first);
 *  - "Make a separate copy" gives this one user its own copy, which follows nothing afterwards;
 *  - "Use a different style" changes which profile is referenced and edits no profile.
 * Local overrides are edited elsewhere (key, group and keyboard colours) and never write into a profile.
 */

/** "Used by 8 keys, 1 group and 2 parts of themes across 5 keyboards". */
internal fun describeUsage(u: StyleUsage?): String {
    if (u == null) return "counting uses…"
    fun n(count: Int, one: String, many: String) = if (count == 0) null else "$count ${if (count == 1) one else many}"
    val parts = listOfNotNull(n(u.buttons.size, "key", "keys"), n(u.groups.size, "group", "groups"), n(u.themes.size, "part of a theme", "parts of themes"))
    if (parts.isEmpty()) return "Not used yet"
    val list = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    return "Used by $list across ${u.keyboards.size} keyboard${if (u.keyboards.size == 1) "" else "s"}"
}

internal fun profileName(ws: Workspace, id: String?) = id?.let { readable(ws.styleProfiles.firstOrNull { p -> p.id == id }?.name, it) } ?: "none"

/** One user's style reference: what it uses, where else that is used, and the three distinct edits. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StyleReference(
    title: String, ws: Workspace, current: String?, usage: StyleUsage?, noneLabel: String,
    onChoose: (String?) -> Unit, onEditShared: (String) -> Unit, onDetach: () -> Unit, onCreateAndUse: (String) -> Unit,
    isReadOnly: (String) -> Boolean = { false },
) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    if (current != null) {
        Text("'${profileName(ws, current)}' · ${describeUsage(usage)}" + if (isReadOnly(current)) " · from a pack" else "", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!isReadOnly(current)) OutlinedButton(onClick = { onEditShared(current) }) { Text("Change this style…") }
            TextButton(onClick = onDetach) { Text(if (isReadOnly(current)) "Make a copy to change it" else "Make a separate copy") }
        }
    } else Text(noneLabel, style = MaterialTheme.typography.bodySmall)
    Text("Use a different style", style = MaterialTheme.typography.labelMedium)
    var naming by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = current == null, onClick = { if (current != null) onChoose(null) }, label = { Text("None") })
        ws.styleProfiles.forEach { p ->
            FilterChip(selected = current == p.id, onClick = { if (current != p.id) onChoose(p.id) }, label = { Text(readable(p.name, p.id)) })
        }
        AssistChip(onClick = { naming = true }, label = { Text("New style…") })
    }
    if (naming) NameDialog("New style", onDismiss = { naming = false }) { naming = false; onCreateAndUse(it) }
}

@Composable
internal fun NameDialog(title: String, initial: String = "", onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onDone(name.trim()) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun lookOf(p: StyleProfile, look: StyleLook) = when (look) {
    StyleLook.NORMAL -> p.normal
    StyleLook.PRESSED -> p.pressed
    StyleLook.SELECTED -> p.selected
    StyleLook.DISABLED -> p.disabled
} ?: StyleProperties()

/**
 * "Change this style": one look at a time (normal, pressed, selected, disabled), each kept separate so a pressed look is
 * never baked into the normal one. Every property is optional: unset means it comes from further down the cascade.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StyleProfileDialog(
    ws: Workspace, profileId: String, usage: StyleUsage?, onDismiss: () -> Unit,
    onRename: (String) -> Unit, onSave: (StyleLook, StyleProperties) -> Unit,
) {
    val profile = ws.styleProfiles.firstOrNull { it.id == profileId } ?: return
    var look by remember(profileId) { mutableStateOf(StyleLook.NORMAL) }
    var props by remember(profileId, look, profile) { mutableStateOf(lookOf(profile, look)) }
    var fieldsBad by remember(profileId, look) { mutableStateOf(false) }
    var name by remember(profileId) { mutableStateOf(profile.name ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Style “${profile.name ?: profile.id}”") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(describeUsage(usage) + ". Saving changes it everywhere it is used.", style = MaterialTheme.typography.bodyMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton(enabled = name.isNotBlank() && name != profile.name, onClick = { onRename(name) }) { Text("Rename") }
                }
                Text("Look", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StyleLook.entries.forEach { l ->
                        FilterChip(selected = look == l, onClick = { look = l }, label = { Text(l.name.lowercase().replaceFirstChar { it.uppercase() }) })
                    }
                }
                if (look != StyleLook.NORMAL) Info("Drawn on top of the normal look while the key is ${look.name.lowercase()}.")
                StyleFieldsForm(props, resetKey = profileId to look, unset = "not set here", setHere = "set in this style",
                    onProps = { props = it }, onBadChange = { fieldsBad = it })
            }
        },
        confirmButton = { TextButton(enabled = !fieldsBad, onClick = { onSave(look, props) }) { Text("Save style") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
internal fun StyleFieldsForm(
    props: StyleProperties,
    resetKey: Any?,
    unset: String,
    setHere: String,
    explain: Map<String, String> = emptyMap(),
    onProps: (StyleProperties) -> Unit,
    onBadChange: (Boolean) -> Unit,
) {
    val bad = remember(resetKey) { mutableStateMapOf<String, Boolean>() }
    fun mark(field: String, isBad: Boolean) {
        bad[field] = isBad
        onBadChange(bad.values.any { it })
    }
    DisposableEffect(resetKey) { onDispose { onBadChange(false) } }
    ColorRow("Background", props.background, explain["style.background"], setHere = setHere, unset = unset) { onProps(props.copy(background = it)) }
    ColorRow("Text colour", props.foreground, explain["style.foreground"], setHere = setHere, unset = unset) { onProps(props.copy(foreground = it)) }
    ColorRow("Border colour", props.borderColor, explain["style.borderColor"], setHere = setHere, unset = unset) { onProps(props.copy(borderColor = it)) }
    NumberField("Text size (sp, 6–96)", props.fontSizeSp, range = 6f..96f, resetKey = resetKey, onBadChange = { mark("fontSize", it) }) {
        onProps(props.copy(fontSizeSp = it))
    }
    NumberField("Text weight (100–900)", props.fontWeight?.toFloat(), range = 100f..900f, integerOnly = true, resetKey = resetKey, onBadChange = { mark("fontWeight", it) }) {
        onProps(props.copy(fontWeight = it?.toInt()))
    }
    NumberField("Corner radius (dp, 0–200)", props.cornerRadiusDp, range = 0f..200f, resetKey = resetKey, onBadChange = { mark("corner", it) }) {
        onProps(props.copy(cornerRadiusDp = it))
    }
    NumberField("Border width (dp, 0–200)", props.borderWidthDp, range = 0f..200f, resetKey = resetKey, onBadChange = { mark("border", it) }) {
        onProps(props.copy(borderWidthDp = it))
    }
    NumberField("Inner padding (dp, 0–200)", props.paddingDp, range = 0f..200f, resetKey = resetKey, onBadChange = { mark("padding", it) }) {
        onProps(props.copy(paddingDp = it))
    }
}

@Composable
internal fun StyleOverrideDialog(
    title: String,
    initial: StyleProperties?,
    explain: Map<String, String> = emptyMap(),
    unset: String = "inherited",
    setHere: String = "set here",
    onDismiss: () -> Unit,
    onReset: (() -> Unit)? = null,
    onSave: (StyleProperties) -> Unit,
) {
    var props by remember(title, initial) { mutableStateOf(initial ?: StyleProperties()) }
    var fieldsBad by remember(title, initial) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StyleFieldsForm(props, resetKey = title to initial, unset = unset, setHere = setHere, explain = explain,
                    onProps = { props = it }, onBadChange = { fieldsBad = it })
                if (onReset != null && props != StyleProperties()) {
                    TextButton(onClick = { onReset(); onDismiss() }) { Text("Reset all overrides") }
                }
            }
        },
        confirmButton = { TextButton(enabled = !fieldsBad, onClick = { onSave(props) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** An optional number: empty means "not set here". */
@Composable
internal fun NumberField(
    label: String,
    value: Float?,
    range: ClosedFloatingPointRange<Float>? = null,
    integerOnly: Boolean = false,
    resetKey: Any? = Unit,
    onBadChange: (Boolean) -> Unit = {},
    onChange: (Float?) -> Unit,
) {
    fun show(v: Float?) = v?.let { if (it % 1f == 0f) it.toInt().toString() else it.toString() } ?: ""
    var text by remember(resetKey) { mutableStateOf(show(value)) }
    var lastEmitted by remember(resetKey) { mutableStateOf(value) }
    LaunchedEffect(value) {
        if (value != lastEmitted) {
            lastEmitted = value
            text = show(value)
        }
    }
    val parsed = if (text.isBlank()) null else if (integerOnly) text.trim().toIntOrNull()?.toFloat() else text.trim().toFloatOrNull()
    val bad = text.isNotBlank() && (parsed == null || !parsed.isFinite() || (range != null && parsed !in range) || (range == null && parsed < 0f))
    LaunchedEffect(bad) { onBadChange(bad) }
    DisposableEffect(resetKey) { onDispose { onBadChange(false) } }
    OutlinedTextField(
        text,
        { t ->
            text = t
            if (t.isBlank()) {
                lastEmitted = null
                onChange(null)
            } else {
                val p = if (integerOnly) t.trim().toIntOrNull()?.toFloat() else t.trim().toFloatOrNull()
                if (p != null && p.isFinite() && (range == null || p in range) && (range != null || p >= 0f)) {
                    lastEmitted = p
                    onChange(p)
                }
            }
        },
        label = { Text(label) }, singleLine = true, isError = bad,
        supportingText = {
            Text(when {
                !bad -> if (text.isBlank()) "Not set here" else ""
                range != null -> "Enter ${if (integerOnly) "${range.start.toInt()}–${range.endInclusive.toInt()}" else "${range.start.let { if (it % 1f == 0f) it.toInt().toString() else it.toString() }}–${range.endInclusive.let { if (it % 1f == 0f) it.toInt().toString() else it.toString() }}"}"
                else -> "A number of 0 or more"
            })
        },
        keyboardOptions = KeyboardOptions(keyboardType = if (integerOnly) KeyboardType.Number else KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
}

private val SLOT_LABELS = mapOf(
    ThemeSlot.KEYBOARD to "Keyboard background", ThemeSlot.GROUP to "Group background", ThemeSlot.BUTTON to "Keys",
    ThemeSlot.POPUP to "Pop-ups", ThemeSlot.CANDIDATE to "Suggestions",
)

/** A theme only refers to styles: choosing a slot's style never edits that style. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemeDialog(
    ws: Workspace, themeId: String, keyboardsUsingTheme: String, usageOf: (String) -> StyleUsage?, onDismiss: () -> Unit,
    onRename: (String) -> Unit, onSlot: (ThemeSlot, String?) -> Unit, onEditShared: (String) -> Unit, onDetach: (ThemeSlot) -> Unit,
) {
    val theme = ws.themes.firstOrNull { it.id == themeId } ?: return
    var name by remember(themeId) { mutableStateOf(theme.name ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Theme “${theme.name ?: theme.id}”") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Info("$keyboardsUsingTheme. A theme only chooses styles; editing a style here edits that shared style.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton(enabled = name.isNotBlank() && name != theme.name, onClick = { onRename(name) }) { Text("Rename") }
                }
                ThemeSlot.entries.forEach { slot ->
                    val current = StyleEditing.slotOf(theme, slot)
                    var choosing by remember(slot) { mutableStateOf(false) }
                    Text(SLOT_LABELS.getValue(slot), style = MaterialTheme.typography.titleSmall)
                    Text(if (current == null) "Default" else "'${profileName(ws, current)}' · ${describeUsage(usageOf(current))}", style = MaterialTheme.typography.bodySmall)
                    FlowRow {
                        Box {
                            TextButton(onClick = { choosing = true }) { Text("Use a different style") }
                            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                                DropdownMenuItem(text = { Text("Default") }, onClick = { choosing = false; onSlot(slot, null) })
                                ws.styleProfiles.forEach { p -> DropdownMenuItem(text = { Text(p.name ?: p.id) }, onClick = { choosing = false; onSlot(slot, p.id) }) }
                            }
                        }
                        if (current != null) {
                            TextButton(onClick = { onEditShared(current) }) { Text("Change…") }
                            TextButton(onClick = { onDetach(slot) }) { Text("Separate copy") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
