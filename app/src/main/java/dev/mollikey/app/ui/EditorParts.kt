package dev.mollikey.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.toColorInt
import dev.mollikey.app.Readiness
import dev.mollikey.app.data.Repository
import dev.mollikey.app.ime.KeyboardView
import dev.mollikey.core.compile.CompiledKey
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.DraftState
import dev.mollikey.core.config.ConfigurationService
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.GroupPreview
import dev.mollikey.core.edit.Describe
import dev.mollikey.core.edit.ThemeSlot
import dev.mollikey.core.edit.FeedbackUsage
import dev.mollikey.core.edit.FeedbackUser
import dev.mollikey.core.edit.LanguageUsage
import dev.mollikey.core.edit.TimingTarget
import dev.mollikey.core.edit.StyleLook
import dev.mollikey.core.edit.StyleUser
import dev.mollikey.core.edit.StyleUsage
import dev.mollikey.core.model.AssetType
import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.FeedbackProfile
import dev.mollikey.core.model.Presentation
import dev.mollikey.core.model.StateCondition
import dev.mollikey.core.model.StateDef
import dev.mollikey.core.model.StateLifetime
import dev.mollikey.core.model.StyleProperties
import dev.mollikey.core.model.Kind
import dev.mollikey.core.model.ObjectRef
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.model.Workspace
import dev.mollikey.core.semantics.EffectType
import dev.mollikey.core.semantics.ParamType
import dev.mollikey.core.semantics.RefKind
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.semantics.EffectSemantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Presets for per-key repeat timing; anything else stays expressible in the JSON configuration. */
internal enum class RepeatSpeed(val label: String, val initialDelayMs: Long, val intervalMs: Long) {
    SLOW("Slow", 600, 120), NORMAL("Normal", 400, 60), FAST("Fast", 300, 35)
}

internal val SWATCHES =listOf("#FF2E2E33", "#FF404048", "#FF2B5CC2", "#FF1E7D4F", "#FFB00020", "#FF6A3FA0", "#FFFFFFFF", "#FF000000")

/** What each swatch is called, for people and screen readers (never a hex code). */
internal val SWATCH_NAMES = mapOf("#FF2E2E33" to "Dark grey", "#FF404048" to "Grey", "#FF2B5CC2" to "Blue", "#FF1E7D4F" to "Green",
    "#FFB00020" to "Red", "#FF6A3FA0" to "Purple", "#FFFFFFFF" to "White", "#FF000000" to "Black")
internal fun colourName(hex: String) = SWATCH_NAMES.entries.firstOrNull { it.key.equals(hex, true) }?.value ?: "a custom colour"

/** Colour choice with the inherited source shown, and a reset that removes the override (sparse, STYLE-001). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorRow(title: String, override: String?, source: String?, setHere: String = "set on this key", unset: String? = null,
                      canReset: Boolean = override != null, onPick: (String?) -> Unit) {
    // The value is named when set, so a colour that isn't one of the swatches is still visible (and readable aloud).
    Text("$title: " + if (override != null) "$setHere (${colourName(override)})" else unset ?: "inherited from ${source ?: "default"}",
        style = MaterialTheme.typography.bodySmall)
    // Wraps on narrow screens instead of squeezing the Reset button.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SWATCHES.forEach { hex ->
            val selected = override.equals(hex, true)
            Box(
                Modifier.size(48.dp)
                    .selectable(selected, role = Role.RadioButton) { onPick(hex) }
                    .semantics { contentDescription = "$title: ${colourName(hex)}" },
                contentAlignment = Alignment.Center
            ) {
                val borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
                if (selected) {
                    Box(
                        Modifier.size(38.dp).border(2.5.dp, MaterialTheme.colorScheme.primary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(30.dp).background(Color(hex.toColorInt()), CircleShape)
                                .border(2.dp, borderColor, CircleShape)
                        )
                    }
                } else {
                    Box(
                        Modifier.size(32.dp).background(Color(hex.toColorInt()), CircleShape)
                            .border(2.dp, borderColor, CircleShape)
                    )
                }
            }
        }
        TextButton(onClick = { onPick(null) }, enabled = canReset, modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) { Text("Reset") }
    }
}

internal object NoEditor : dev.mollikey.core.runtime.EditorPort {
    override fun commitText(text: String) = true
    override fun setComposingText(text: String) {}
    override fun finishComposingText() {}
    override fun textBeforeCursor(maxChars: Int) = ""
    override fun hasSelection() = false
    override fun deleteSelection() {}
    override fun deleteBefore(utf16Units: Int) {}
    override fun performAction(action: dev.mollikey.core.model.EditorActionKind) = false
    override val isMultiLine = false
    override val isSensitive = false
}

internal object NoPlatform : dev.mollikey.core.runtime.PlatformPort {
    override fun playAudio(asset: dev.mollikey.core.model.Asset) = false
    override fun speak(text: String, languageTag: String?) = false
    override fun commitImage(asset: dev.mollikey.core.model.Asset) = false
    override fun switchToNextInputMethod() = false
    override fun notice(message: String) {}
}

@Composable
internal fun ScopeRow(text: String, selected: Boolean, onSelect: () -> Unit) {
    // 48 dp: the radio itself has no touch size of its own (onClick = null), so the row is the target (ATF TouchTargetSizeCheck).
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onSelect)
        .semantics(mergeDescendants = true) {}.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null, modifier = Modifier.clearAndSetSemantics {})
        Spacer(Modifier.width(8.dp)); Text(text)
    }
}

/**
 * Choose an Effect and its parameters for one trigger. The form is generated from [EffectSemantics.types]: text and
 * number fields, choices, and pickers of existing objects for references. Nothing is saved here; the caller sends the
 * result through a validating service command.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EffectDialog(
    triggerName: String, current: Effect?, ws: Workspace, editorShortcuts: Boolean = false, onDismiss: () -> Unit,
    canSave: Boolean = true, extra: (@Composable () -> Unit)? = null, onSave: (Effect) -> Unit,
) {
    var type by remember { mutableStateOf(current?.let(EffectSemantics::typeOf) ?: EffectSemantics.types.first()) }
    val values = remember { mutableStateMapOf<String, String>().apply { current?.let { putAll(EffectSemantics.values(it)) } } }
    var choosingType by remember { mutableStateOf(false) }
    val wsIndex = remember(ws) { dev.mollikey.core.model.WorkspaceIndex(ws) }
    val built = EffectSemantics.build(type, type.params.associate { it.field to (values[it.field] ?: "") })
    val problems = remember(built, wsIndex) { built?.let { EffectSemantics.problems(it, wsIndex) }.orEmpty() }
    fun choose(effect: Effect) {
        type = EffectSemantics.typeOf(effect)
        values.clear()
        values.putAll(EffectSemantics.values(effect))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$triggerName does…") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                extra?.invoke()
                if (editorShortcuts) {
                    val newline = Effect.CommitText("", "\n")
                    val send = Effect.EditorAction("", dev.mollikey.core.model.EditorActionKind.SEND)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = (built as? Effect.CommitText)?.text == newline.text,
                            onClick = { choose(newline) }, label = { Text("New line") },
                            modifier = Modifier.heightIn(min = 48.dp))
                        FilterChip(selected = (built as? Effect.EditorAction)?.action == send.action,
                            onClick = { choose(send) }, label = { Text("Send message") },
                            modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                Box {
                    OutlinedButton(onClick = { choosingType = true }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text(type.title) }
                    DropdownMenu(expanded = choosingType, onDismissRequest = { choosingType = false }) {
                        EffectSemantics.types.forEach { t ->
                            DropdownMenuItem(text = { Text(t.title) }, onClick = { type = t; values.clear(); choosingType = false })
                        }
                    }
                }
                type.params.forEach { p ->
                    val value = values[p.field] ?: ""
                    when (val pt = p.type) {
                        ParamType.Text, ParamType.Number -> {
                            val stateValuePicker = p.field == "value" && (type.name == "SetState" || type.name == "SetStateAndReset")
                            val selectedStateId = if (stateValuePicker) values["stateId"]?.takeIf { it.isNotEmpty() } else null
                            val targetState = selectedStateId?.let { wsIndex.states[it] }
                            when {
                                stateValuePicker && targetState != null && targetState.values.isNotEmpty() -> {
                                    Text(p.label, style = MaterialTheme.typography.labelMedium)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        targetState.values.forEach { v ->
                                            FilterChip(
                                                selected = value == v,
                                                onClick = { values[p.field] = v },
                                                label = { Text(v) },
                                                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "${p.label}: $v" },
                                            )
                                        }
                                    }
                                }
                                stateValuePicker && selectedStateId == null && ws.states.isNotEmpty() -> {
                                    Text(p.label, style = MaterialTheme.typography.labelMedium)
                                    Text(
                                        "Choose a state first.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                else -> OutlinedTextField(value, { values[p.field] = it }, label = { Text(p.label) }, singleLine = true,
                                    modifier = Modifier.fillMaxWidth())
                            }
                        }
                        is ParamType.Choice -> {
                            Text(p.label, style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                pt.values.forEach { v ->
                                    FilterChip(
                                        selected = value == v,
                                        onClick = { values[p.field] = v },
                                        label = { Text(v.lowercase()) },
                                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "${p.label}: ${v.lowercase()}" },
                                    )
                                }
                            }
                        }
                        is ParamType.Ref -> {
                            Text(p.label, style = MaterialTheme.typography.labelMedium)
                            val selectedStateId = values["stateId"]?.takeIf { it.isNotEmpty() }
                            val options = refOptions(ws, pt.kind).let { opts ->
                                if (type.name == "SetStateAndReset" && p.field == "resetStateId" && selectedStateId != null) {
                                    opts.filterNot { (id, _) -> id == selectedStateId }
                                } else opts
                            }
                            if (options.isEmpty()) {
                                Text(
                                    if (type.name == "SetStateAndReset" && p.field == "resetStateId") "Need another state to reset."
                                    else "None available.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    options.forEach { (id, label) ->
                                        FilterChip(
                                            selected = value == id,
                                            onClick = {
                                                values[p.field] = id
                                                if (p.field == "stateId" && (type.name == "SetState" || type.name == "SetStateAndReset")) {
                                                    val newValues = wsIndex.states[id]?.values.orEmpty()
                                                    if (values["value"] !in newValues) values.remove("value")
                                                    if (type.name == "SetStateAndReset" && values["resetStateId"] == id) {
                                                        values.remove("resetStateId")
                                                    }
                                                }
                                            },
                                            label = { Text(label) },
                                            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "${p.label}: $label" },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                when {
                    built == null -> Text("Fill in every field.", style = MaterialTheme.typography.bodySmall)
                    problems.isNotEmpty() -> problems.forEach { problem ->
                        Text(problem.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    else -> Text(
                        "Result: " + EffectSemantics.describe(
                            built,
                            { id -> groupTitle(ws, id) },
                            { id -> wsIndex.keyboards[id]?.name ?: id },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = { TextButton(enabled = built != null && problems.isEmpty() && canSave, onClick = { built?.let(onSave) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Existing objects an Effect parameter can refer to, as (id, author-facing label). */
internal fun refOptions(ws: Workspace, kind: RefKind): List<Pair<String, String>> = when (kind) {
    RefKind.STATE -> ws.states.map { it.id to it.id }
    RefKind.GROUP -> ws.groups.map { it.id to groupTitle(ws, it.id) } + ws.groupVariants.map { it.id to groupTitle(ws, it.id) }
    RefKind.KEYBOARD -> ws.keyboards.map { it.id to (it.name ?: it.id) }
    RefKind.LANGUAGE_PROFILE -> ws.languageProfiles.map { it.id to it.id }
    RefKind.ASSET -> ws.assets.map { it.id to "${it.id} (${it.type.name.lowercase()})" }
    RefKind.PAYLOAD -> ws.payloads.map { it.id to (it.text ?: it.id) }
}

/** Choose which shared object a keyboard refers to (or none). Choosing never edits the object itself. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReferenceChoice(title: String, current: String?, options: List<Pair<String, String>>, usage: (String) -> String, onChoose: (String?) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = current == null, onClick = { if (current != null) onChoose(null) }, label = { Text("None") },
            modifier = Modifier.heightIn(min = 48.dp))
        options.forEach { (id, label) ->
            FilterChip(selected = current == id, onClick = { if (current != id) onChoose(id) }, label = { Text(label) },
                modifier = Modifier.heightIn(min = 48.dp))
        }
    }
    current?.let { Text("'$it' is ${usage(it)}; choosing another doesn't change it.", style = MaterialTheme.typography.bodySmall) }
}
/** The first free cell of a group (rows, then columns), or null when its layout is full. */
internal fun firstFree(ws: Workspace, groupId: String): Pair<Int, Int>? {
    val g = ws.groups.firstOrNull { it.id == groupId } ?: return null
    val l = ws.layouts.firstOrNull { it.id == g.layoutId } ?: return null
    for (r in 0 until l.rows) for (c in 0 until l.columns)
        if (g.placements.none { r in it.row until it.row + it.rowSpan && c in it.column until it.column + it.columnSpan }) return r to c
    return null
}

@Composable
internal fun SizeDialog(title: String, warning: String?, rows: Int, columns: Int, onDismiss: () -> Unit, onSave: (Int, Int) -> Unit) {
    var r by remember { mutableStateOf(rows.toString()) }
    var c by remember { mutableStateOf(columns.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                warning?.let { Text(it, fontWeight = FontWeight.SemiBold) }
                OutlinedTextField(r, { r = it }, label = { Text("Rows") }, singleLine = true)
                OutlinedTextField(c, { c = it }, label = { Text("Columns") }, singleLine = true)
            }
        },
        confirmButton = {
            val rr = r.trim().toIntOrNull(); val cc = c.trim().toIntOrNull()
            TextButton(enabled = rr != null && cc != null, onClick = { onSave(rr!!, cc!!) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
/** Choose an asset to show (or none). Icons and images are both pictures; a key shows one of them, not both. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssetChoice(title: String, current: String?, ws: Workspace, onChoose: (String?) -> Unit) {
    Text(title, style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = current == null, onClick = { onChoose(null) }, label = { Text("None") },
            modifier = Modifier.heightIn(min = 48.dp))
        ws.assets.filter { it.type == AssetType.ICON || it.type == AssetType.IMAGE }.forEach { a ->
            FilterChip(selected = current == a.id, onClick = { onChoose(a.id) }, label = { Text(assetTitle(a)) },
                modifier = Modifier.heightIn(min = 48.dp))
        }
    }
}
/** Text and spoken description a variant shows; empty fields inherit the base. */
@Composable
internal fun VariantTextDialog(title: String, current: Presentation?, onDismiss: () -> Unit, onSave: (String?, String?) -> Unit) {
    var text by remember { mutableStateOf(current?.text.orEmpty()) }
    var description by remember { mutableStateOf(current?.contentDescription.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("When $title") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, label = { Text("Text (empty = inherited)") }, singleLine = true)
                OutlinedTextField(description, { description = it }, label = { Text("Spoken (empty = inherited)") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text.ifEmpty { null }, description.ifEmpty { null }) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Each selected value is required; Any leaves that state unconstrained. D35 has no priority or expression language. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VariantConditionsFields(ws: Workspace, conditions: List<StateCondition>, onChange: (List<StateCondition>) -> Unit) {
    Text("All selected values must hold.", style = MaterialTheme.typography.bodySmall)
    ws.states.forEach { state ->
        Text(state.id, style = MaterialTheme.typography.labelMedium)
        fun choose(value: String?) {
            onChange(conditions.filterNot { it.stateId == state.id } + listOfNotNull(value?.let { StateCondition(state.id, it) }))
        }
        val selected = conditions.firstOrNull { it.stateId == state.id }?.value
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = selected == null, onClick = { choose(null) }, label = { Text("Any") },
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "${state.id}: any value" })
            state.values.forEach { value ->
                FilterChip(selected = selected == value, onClick = { choose(value) }, label = { Text(value) },
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "${state.id} = $value" })
            }
        }
    }
}

@Composable
internal fun VariantConditionsDialog(ws: Workspace, current: List<StateCondition>, onDismiss: () -> Unit, onSave: (List<StateCondition>) -> Unit) {
    var conditions by remember { mutableStateOf(current) }
    AlertDialog(
        modifier = Modifier.systemBarsPadding().imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        onDismissRequest = onDismiss,
        title = { Text("Conditions") },
        text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VariantConditionsFields(ws, conditions) { conditions = it }
        } },
        confirmButton = { TextButton(enabled = conditions.isNotEmpty(), onClick = { onSave(conditions) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Choose one or more conditions, then what this key shows while all hold. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewVariantDialog(ws: Workspace, onDismiss: () -> Unit, onCreate: (List<StateCondition>, String?, String?, String?) -> Unit) {
    var conditions by remember { mutableStateOf<List<StateCondition>>(emptyList()) }
    var text by remember { mutableStateOf("") }
    var symbol by remember { mutableStateOf<String?>(null) }
    var colour by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        modifier = Modifier.systemBarsPadding().imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        onDismissRequest = onDismiss,
        title = { Text("Add state variant") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VariantConditionsFields(ws, conditions) { conditions = it }
                OutlinedTextField(text, { text = it }, label = { Text("What it shows then (optional)") }, singleLine = true)
                Text("Symbol (optional)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = symbol == null, onClick = { symbol = null }, label = { Text("None") },
                        modifier = Modifier.heightIn(min = 48.dp))
                    dev.mollikey.core.model.KeySymbols.all.forEach { (name, said) ->
                        val v = SymbolIcons.vector(name) ?: return@forEach
                        IconButton(onClick = { symbol = name }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = "Variant symbol $said"; selected = symbol == name }) {
                            Icon(v, contentDescription = null)
                        }
                    }
                }
                ColorRow("Key colour (optional)", colour, null, setHere = "set in this state", unset = "inherited") { colour = it }
            }
        },
        confirmButton = {
            TextButton(
                enabled = conditions.isNotEmpty() && (text.isNotEmpty() || symbol != null || colour != null),
                onClick = { onCreate(conditions, text.ifEmpty { null }, symbol, colour) },
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A state's definition: its values, initial value and lifetime. Generic: no Shift or Caps-lock types. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StateDialog(def: StateDef, onDismiss: () -> Unit, onSave: (String, StateLifetime, String?, String?) -> Unit) {
    var initial by remember { mutableStateOf(def.initial) }
    var lifetime by remember { mutableStateOf(def.lifetime) }
    var reset by remember { mutableStateOf(def.resetValue) }
    var newValue by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("State ${def.id}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Values: ${def.values.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(newValue, { newValue = it }, label = { Text("Add a value") }, singleLine = true)
                Text("Starts as", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { def.values.forEach { v -> FilterChip(selected = initial == v, onClick = { initial = v }, label = { Text(v) }, modifier = Modifier.heightIn(min = 48.dp)) } }
                Text("Lifetime", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = lifetime == StateLifetime.STICKY, onClick = { lifetime = StateLifetime.STICKY; reset = null }, label = { Text("Sticky") }, modifier = Modifier.heightIn(min = 48.dp))
                    FilterChip(selected = lifetime == StateLifetime.ONE_SHOT, onClick = { lifetime = StateLifetime.ONE_SHOT }, label = { Text("One-shot") }, modifier = Modifier.heightIn(min = 48.dp))
                }
                if (lifetime == StateLifetime.ONE_SHOT) {
                    Text("After typing, back to", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { def.values.forEach { v -> FilterChip(selected = (reset ?: def.initial) == v, onClick = { reset = v }, label = { Text(v) }, modifier = Modifier.heightIn(min = 48.dp)) } }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(initial, lifetime, reset, newValue.trim().ifEmpty { null }) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A new state: id, values (comma separated), initial value and lifetime. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewStateDialog(onDismiss: () -> Unit, onCreate: (String, List<String>, String, StateLifetime) -> Unit) {
    var id by remember { mutableStateOf("") }
    var values by remember { mutableStateOf("off, on") }
    var lifetime by remember { mutableStateOf(StateLifetime.STICKY) }
    val list = values.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New state") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(id, { id = it.lowercase() }, label = { Text("Id (for example: mode)") }, singleLine = true)
                OutlinedTextField(values, { values = it }, label = { Text("Values, comma separated; the first is the start") }, singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = lifetime == StateLifetime.STICKY, onClick = { lifetime = StateLifetime.STICKY }, label = { Text("Sticky") }, modifier = Modifier.heightIn(min = 48.dp))
                    FilterChip(selected = lifetime == StateLifetime.ONE_SHOT, onClick = { lifetime = StateLifetime.ONE_SHOT }, label = { Text("One-shot") }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        },
        confirmButton = { TextButton(enabled = id.isNotBlank() && list.size >= 2, onClick = { onCreate(id.trim(), list, list.first(), lifetime) }) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
