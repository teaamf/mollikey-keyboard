package dev.mollikey.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.mollikey.core.compile.CompiledKey
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.edit.Describe
import dev.mollikey.core.edit.KeyAction
import dev.mollikey.core.edit.FeedbackUsage
import dev.mollikey.core.edit.FeedbackUser
import dev.mollikey.core.edit.StyleUsage
import dev.mollikey.core.edit.StyleUser
import dev.mollikey.core.edit.TimingTarget
import dev.mollikey.core.model.Binding
import dev.mollikey.core.model.Button
import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.FeedbackProfile
import dev.mollikey.core.model.Presentation
import dev.mollikey.core.model.StateVariant
import dev.mollikey.core.model.StyleProperties
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.model.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How the key resolves where it is used (for "inherited from …" lines); absent while the key is in no group. */
private class KeyContext(val key: CompiledKey, val explain: Map<String, String>)

/**
 * One key (D43, D45). The label and tap action save together. Other gestures have their own disclosure.
 * Usage, appearance, feedback, states and timing wait under "More settings". Opened from a
 * group's cell, a key used elsewhere asks "everywhere" or "only here" before saving.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeyScreen(a: Authoring, ws: Workspace, buttonId: String, spot: Spot?, go: (Route) -> Unit, replace: (Route) -> Unit, back: () -> Unit,
                       scopeConfirmed: Boolean = false) {
    val button = ws.buttons.firstOrNull { it.id == buttonId } ?: run { Text("This key no longer exists.", Modifier.padding(16.dp)); return }
    val placementBackground = spot?.let { at ->
        ws.groups.firstOrNull { it.id == at.groupId }?.placements
            ?.firstOrNull { it.row == at.row && it.column == at.column }?.background
    }
    val places = remember(ws) { ws.groups.sumOf { g -> g.placements.count { it.buttonId == buttonId } } }
    var scopeAgreed by remember(buttonId) { mutableStateOf(false) }
    var wantContext by remember(buttonId) { mutableStateOf(false) }
    val ctx by produceState<KeyContext?>(null, ws, buttonId, spot, wantContext) {
        if (!wantContext) return@produceState
        value = withContext(Dispatchers.Default) {
            val s = spot ?: ws.groups.firstNotNullOfOrNull { g -> g.placements.firstOrNull { it.buttonId == buttonId }?.let { Spot(g.id, it.row, it.column) } }
                ?: return@withContext null
            val gid = s.contextGroupId ?: s.groupId
            val pv = a.config.groupPreview(gid) ?: return@withContext null
            val k = pv.bundle.keyboard(pv.keyboardId).groups[gid]?.keys?.firstOrNull { it.row == s.row && it.column == s.column } ?: return@withContext null
            val board = ws.keyboards.firstOrNull { it.id == s.keyboardId } ?: ws.keyboards.firstOrNull { gid in it.groupIds }
            KeyContext(k, board?.let { a.config.explain(it.id, gid, k.buttonId) }.orEmpty())
        }
    }

    /** Change this key, or a separate copy of it for this cell only when "only here" is chosen. */
    fun change(done: String, command: (String) -> EditResult) {
        a.perform(done) { command(buttonId) }
    }

    // The basics: what it shows and what it does. They save by themselves shortly after you stop, like every other
    // change (D46), and on leaving the page; nothing typed is lost. Typed values reload only when undo/redo restores
    // another version, never under the author's fingers while a save is in flight.
    val savedAction = remember(ws, buttonId) { tapAction(ws, button) }
    var label by remember(buttonId, a.historyVersion) { mutableStateOf(button.presentation.text.orEmpty()) }
    var action by remember(buttonId, a.historyVersion) { mutableStateOf(savedAction) }
    val dirty = label != button.presentation.text.orEmpty() || action != savedAction
    // Only a pack's key is read-only (D57: built-ins are edited in place). Built-ins aren't deleted (Restore needs them).
    val readOnly = buttonId in a.readOnly.buttons
    val deletable = buttonId !in a.builtIn.buttons
    var deleting by remember(buttonId) { mutableStateOf(false) }
    /** Your own copy: in a group's cell it takes this key's place there; from the library it is a new key of yours. */
    fun copy() {
        if (spot != null && spot.groupId !in a.readOnly.groups)
            a.perform("Made your copy of “${keyTitle(button)}” for this spot.", then = { r -> r.createdId?.let { replace(Route.Key(it, spot)) } }) {
                a.config.detachCopy(spot.groupId, spot.row, spot.column)
            }
        else a.create("Made your copy of “${keyTitle(button)}”. It is in Library › Keys.", { w -> dev.mollikey.core.edit.Copying.copyKey(w, buttonId) }) { id -> replace(Route.Key(id)) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ScreenHeader(keyTitle(button), null, onBack = null) {
            var menu by remember { mutableStateOf(false) }
            Box {
                IconAction(Icons.Filled.MoreVert, "Key options") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Copy") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = { menu = false; copy() })
                    if (deletable) DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; deleting = true })
                }
            }
        }
        if (deleting) ConfirmDelete("Delete “${keyTitle(button)}”?",
            if (places == 0) "" else "Leaves " + groupsByKey(ws)[buttonId].orEmpty().joinToString { groupTitle(ws, it) },
            onDismiss = { deleting = false }) {
            deleting = false
            a.perform("Deleted “${keyTitle(button)}”.", then = { back() }) { a.config.edit { w -> dev.mollikey.core.edit.Deleting.deleteKey(w, buttonId) } }
        }
        if (!readOnly) RestoreOriginal(a, dev.mollikey.core.model.Kind.BUTTON, buttonId, "key")
        // UX review (24 October): a key in a shared group changes every keyboard that reaches it (English's letters are
        // also Chinese, Japanese and the communication board's). Said before editing, as names, not a paragraph.
        val usages by produceState<List<String>?>(null, ws, buttonId) {
            value = withContext(Dispatchers.Default) {
                a.config.usage(buttonId)?.keyboards.orEmpty().mapNotNull { id -> ws.keyboards.firstOrNull { it.id == id }?.let { readable(it.name, it.id) } }.sorted()
            }
        }
        val reaches = usages ?: run { Text("Checking uses…"); return@Column }
        if (reaches.size > 1) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) {}) {
            Icon(Icons.Filled.Keyboard, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(reaches.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp).weight(1f).semantics { contentDescription = "Changes show on ${reaches.joinToString(", ")}" })
            Info("A change to this key shows on all of these keyboards.", "Keyboards")
        }
        // A key used in several places: where changes go is decided before editing, not at save time. "Only here"
        // makes the separate copy now, and the page continues on that copy.
        val detachedToSingleGroup = scopeConfirmed && spot != null && places <= 1
        val shared = places > 1 || (reaches.size > 1 && !detachedToSingleGroup)
        if (shared && !readOnly) ScopeRow("Everywhere", scopeAgreed) { scopeAgreed = true }
        if (spot != null && shared && !scopeAgreed && !scopeConfirmed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (places == 1) "In 1 place" else "In $places places", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Info("Everywhere changes this shared key. Only this keyboard makes this occurrence independent. Only this group changes this spot on every keyboard sharing the group.", "Edit scope")
            }
            spot.keyboardId?.takeIf { it !in a.readOnly.keyboards }?.let { keyboardId ->
                ScopeRow("Only this keyboard", false) {
                    a.perform("This key is now independent on ${ws.keyboards.firstOrNull { it.id == keyboardId }?.name ?: keyboardId}.", then = { r ->
                        val at = r.createdPlacement
                        val id = r.createdId
                        if (id != null && at != null) replace(Route.Key(id,
                            Spot(at.groupId, at.row, at.column, keyboardId, at.contextGroupId), SharedKeyOrigin(buttonId, spot), scopeConfirmed = true))
                    }) { a.config.isolateKeyForKeyboard(keyboardId, spot.contextGroupId ?: spot.groupId, spot.row, spot.column) }
                }
            }
            if (spot.groupId !in a.readOnly.groups) ScopeRow("Only this group", false) {
                a.perform("This spot now has its own copy of “${keyTitle(button)}”.", then = { r -> r.createdId?.let {
                    replace(Route.Key(it, spot, SharedKeyOrigin(buttonId, spot), scopeConfirmed = true))
                } }) {
                    a.config.detachCopy(spot.groupId, spot.row, spot.column)
                }
            }
        } else if (spot == null && shared && !readOnly && !scopeAgreed && !scopeConfirmed) {
            val firstGroup = remember(ws, buttonId) { groupsByKey(ws)[buttonId]?.firstOrNull() }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "This key is used in ${if (places == 1) "1 place" else "$places places"}. Choose Everywhere to edit all of them, or open a group to change only one place.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { if (firstGroup != null) go(Route.Group(firstGroup)) else back() },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text("Return to group") }
            }
        }
        if (readOnly) {
            ReadOnlyBanner("key", packOf(ws, dev.mollikey.core.model.Kind.BUTTON, buttonId)) { copy() }
            Text(savedAction.describe(ws)); return@Column
        }
        // Scope is chosen before any field/automatic save exists. A later local choice cannot flush an old shared edit.
        if (shared && !scopeAgreed && !scopeConfirmed) return@Column
        OutlinedTextField(label, { label = it }, label = { Text("Label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        SectionTitle("On tap")
        ActionForm(a, ws, action, label) { action = it }
        val editingHistory = a.historyVersion
        fun saveBasics() {
            if (!dirty || !action.ready || a.historyVersion != editingHistory) return
            val newLabel = label; val newAction = action
            a.perform("Saved “${newLabel.ifEmpty { keyTitle(button) }}”.") {
                a.config.edit { w ->
                    if (a.historyVersion != editingHistory) throw dev.mollikey.core.edit.Refusal("Pending edit discarded after Undo or Redo.")
                    val currentPres = w.buttons.firstOrNull { it.id == buttonId }?.presentation ?: dev.mollikey.core.model.Presentation()
                    val labelled = if (newLabel != currentPres.text.orEmpty()) dev.mollikey.core.edit.ButtonEditing.setPresentation(
                        w, buttonId, newLabel, currentPres.iconAssetId, currentPres.imageAssetId, currentPres.contentDescription) else w
                    if (newAction != savedAction) KeyAction.setTap(labelled, buttonId, newAction) else labelled
                }
            }
        }
        LaunchedEffect(label, action) { if (dirty && action.ready) { kotlinx.coroutines.delay(700); saveBasics() } }
        val latestSave by rememberUpdatedState(::saveBasics)
        DisposableEffect(buttonId) { onDispose { latestSave() } }
        if (!action.ready) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(when (action) {
                is KeyAction.SendPicture -> "Choose a picture"
                is KeyAction.SendRecording, is KeyAction.PlayAloud -> "Choose or record a sound"
                is KeyAction.GoTo -> "Choose a group"
                else -> "Fill in the words"
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        MoreSettings("More interactions") { KeyInteractions(a, ws, button, ::change) }
        MoreSettings("More settings") {
            LaunchedEffect(Unit) { wantContext = true }
            KeyMoreSettings(a, ws, button, ctx, placementBackground, go, ::change)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyInteractions(a: Authoring, ws: Workspace, button: Button, change: (String, (String) -> EditResult) -> Unit) {
    val buttonId = button.id
    key(buttonId) {
        GestureBindingRows(ws, button.bindings.filter { it.trigger != Trigger.TAP },
            Trigger.entries.filter { it != Trigger.TAP && it != Trigger.REPEAT }, editorShortcuts = true,
            onRemove = { trigger -> change("Removed.") { id -> a.config.removeInteractionBinding(id, trigger) } },
        ) { trigger, effect, distance ->
            change("Gesture saved.") { id -> a.config.setInteractionBinding(id, trigger, effect, distance) }
        }
    }

    val hasTap = button.bindings.any { it.trigger == Trigger.TAP }
    val usesLongPress = button.bindings.any { it.trigger == Trigger.LONG_PRESS }
    val repeats = button.bindings.any { it.trigger == Trigger.REPEAT }
    if (hasTap) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(repeats, enabled = !usesLongPress || repeats, role = Role.Switch) {
            change(if (repeats) "No longer repeats." else "Repeats while held.") { id -> a.config.setRepeat(id, !repeats) }
        }.semantics(mergeDescendants = true) {}.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Repeat while held")
                if (usesLongPress && !repeats) Text("Uses long-press", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = repeats, onCheckedChange = null, enabled = !usesLongPress || repeats, modifier = Modifier.clearAndSetSemantics {})
        }
    }
    if (repeats) {
        val own = button.interaction?.repeatIntervalMs
        Text("Speed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RepeatSpeed.entries.forEach { sp ->
                FilterChip(selected = own == sp.intervalMs, onClick = { change("Repeat speed saved.") { id -> a.config.setRepeatTiming(id, sp.initialDelayMs, sp.intervalMs) } },
                    label = { Text(sp.label) }, modifier = Modifier.heightIn(min = 48.dp))
            }
            IconAction(Icons.Filled.SettingsBackupRestore, "Default speed", enabled = own != null) { change("Repeat speed back to default.") { id -> a.config.setRepeatTiming(id, null, null) } }
        }
    }
}

private data class PendingGesture(
    val trigger: Trigger, val current: Binding?, val inherited: Binding?,
    val save: (Trigger, Effect, Float?) -> Unit,
)

/** One gesture row edits an action and, where applicable, the distance of each step. */
@Composable
private fun GestureBindingRows(
    ws: Workspace, bindings: List<Binding>, offered: List<Trigger>, inherited: List<Binding> = emptyList(),
    editorShortcuts: Boolean = false, onRemove: (Trigger) -> Unit, onSave: (Trigger, Effect, Float?) -> Unit,
) {
    var editing by remember { mutableStateOf<PendingGesture?>(null) }
    fun edit(trigger: Trigger) {
        editing = PendingGesture(trigger, bindings.firstOrNull { it.trigger == trigger },
            inherited.firstOrNull { it.trigger == trigger }, onSave)
    }
    for (binding in bindings.sortedBy { it.trigger }) {
        val trigger = binding.trigger
        val name = Describe.trigger(trigger)
        val effect = ws.effects.firstOrNull { it.id == binding.effectId }
        val distance = binding.stepDistanceDp ?: inherited.firstOrNull { it.trigger == trigger }?.stepDistanceDp
            ?: Binding.DEFAULT_STEP_DISTANCE_DP
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("$name: ${Describe.effect(effect, { groupTitle(ws, it) }, { id -> ws.keyboards.firstOrNull { k -> k.id == id }?.name ?: id })}", style = MaterialTheme.typography.bodyMedium)
                if (trigger.stepDirection != null) Text("${distance.displayDp()} dp per step", style = MaterialTheme.typography.bodySmall)
            }
            IconAction(Icons.Filled.Edit, "Change $name") { edit(trigger) }
            IconAction(Icons.Filled.RemoveCircleOutline, "Remove $name") { onRemove(trigger) }
        }
    }
    val unbound = offered.filter { trigger -> bindings.none { it.trigger == trigger } }
    var adding by remember { mutableStateOf(false) }
    if (unbound.isNotEmpty()) Box {
        CompactIconTextButton(Icons.Filled.Add, "Gesture", "Add a gesture") { adding = true }
        DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
            unbound.forEach { trigger -> DropdownMenuItem(text = { Text(Describe.trigger(trigger)) }, onClick = { adding = false; edit(trigger) }) }
        }
    }
    editing?.let { gesture ->
        val trigger = gesture.trigger
        val direction = trigger.stepDirection
        val source = gesture.current ?: gesture.inherited
        val action = ws.effects.firstOrNull { it.id == source?.effectId } ?: direction?.let { Effect.MoveCursor("", it) }
        var distance by remember(gesture) { mutableStateOf(gesture.current?.stepDistanceDp?.displayDp().orEmpty()) }
        val number = distance.trim().replace(',', '.').toFloatOrNull()
        val valid = direction == null || distance.isBlank() || (number != null && number in Binding.STEP_DISTANCE_RANGE)
        val inheritedDistance = gesture.inherited?.stepDistanceDp ?: Binding.DEFAULT_STEP_DISTANCE_DP
        EffectDialog(Describe.trigger(trigger), action, ws, editorShortcuts = editorShortcuts && direction == null,
            onDismiss = { editing = null }, canSave = valid, extra = if (direction == null) null else {
                { OutlinedTextField(distance, { distance = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Step distance (dp)") }, placeholder = { Text(inheritedDistance.displayDp()) },
                    isError = !valid, supportingText = if (valid) null else { { Text("Use 1–400 dp.") } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)) }
            },
        ) { effect -> editing = null; gesture.save(trigger, effect, number.takeIf { direction != null }) }
    }
}

private fun Float.displayDp() = if (this == toInt().toFloat()) toInt().toString() else toString()

/** Everything about a key beyond the basics, moved here unchanged in meaning from the earlier inspector. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyMoreSettings(a: Authoring, ws: Workspace, button: Button, ctx: KeyContext?, placementBackground: String?,
                            go: (Route) -> Unit, change: (String, (String) -> EditResult) -> Unit) {
    val buttonId = button.id
    val explain = ctx?.explain.orEmpty()

    // Where it is used: open a group, or put the key in one more.
    SectionTitle("Used in")
    val inGroups = remember(ws) { groupsByKey(ws)[buttonId].orEmpty() }
    if (inGroups.isEmpty()) Text("Nowhere yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    inGroups.forEach { g -> NavRow(groupTitle(ws, g), ws.keyboards.filter { g in it.groupIds }.joinToString { it.name ?: it.id }.ifEmpty { null }) { go(Route.Group(g)) } }
    var placing by remember(buttonId) { mutableStateOf(false) }
    CompactIconTextButton(Icons.Filled.Add, "Group", "Put it in a group") { placing = true }
    if (placing) AlertDialog(onDismissRequest = { placing = false }, confirmButton = {}, title = { Text("Put it in") },
        dismissButton = { TextButton(onClick = { placing = false }) { Text("Cancel") } },
        text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
            ws.groups.sortedBy { it.id in a.builtIn.groups }.forEach { g ->
                val free = freeCell(ws, g.id)
                val title = groupTitle(ws, g.id)
                NavRow(title, if (free == null) "full" else null) {
                    placing = false
                    if (free == null) a.say("$title is full. Open the group and make its grid bigger.")
                    else a.perform("Put “${keyTitle(button)}” in $title.") { a.config.addPlacement(g.id, buttonId, free.first, free.second) }
                }
            }
        } })

    // What the key shows besides its label: one picture (D45: one chooser, readable names, files added here too).
    SectionTitle("Picture")
    MediaChoice(a, ws, dev.mollikey.core.model.AssetType.IMAGE, button.presentation.imageAssetId ?: button.presentation.iconAssetId) { id ->
        change("Picture saved.") { k -> a.config.setButtonPresentation(k, button.presentation.text, null, id, button.presentation.contentDescription) }
    }
    if (button.presentation.imageAssetId != null || button.presentation.iconAssetId != null)
        CompactIconTextButton(Icons.Filled.HideImage, "None", "No picture") { change("Picture removed.") { k -> a.config.setButtonPresentation(k, button.presentation.text, null, null, button.presentation.contentDescription) } }
    // A symbol instead of the words (D54): MolliKey's own set, so a row of tools reads as one family.
    SectionTitle("Symbol", "Shown instead of the label, in the key's text colour. Give the key a spoken name too.")
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        val current = button.presentation.symbol
        FilterChip(selected = current == null, onClick = { if (current != null) change("Shows its label.") { k -> a.config.setKeySymbol(k, null) } },
            label = { Text("None") }, modifier = Modifier.heightIn(min = 48.dp))
        dev.mollikey.core.model.KeySymbols.all.forEach { (name, said) ->
            val v = SymbolIcons.vector(name) ?: return@forEach
            IconButton(onClick = { if (current != name) change("Shows $said.") { k -> a.config.setKeySymbol(k, name) } },
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { selected = current == name }) {
                Icon(v, contentDescription = said, tint = if (current == name) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    modifier = if (current == name) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp)).padding(4.dp) else Modifier)
            }
        }
    }
    var description by remember(buttonId, a.historyVersion) { mutableStateOf(button.presentation.contentDescription.orEmpty()) }
    val latestButtonId by rememberUpdatedState(buttonId)
    val latestDescription by rememberUpdatedState(description)
    val latestSavedDescription by rememberUpdatedState(button.presentation.contentDescription.orEmpty())
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(description, { description = it }, label = { Text("Spoken name") }, singleLine = true, modifier = Modifier.weight(1f),
            leadingIcon = { Icon(Icons.Filled.RecordVoiceOver, contentDescription = null) })
        Info("What screen readers say for this key. Needed when the key shows a picture or symbol instead of words.", "Spoken name")
    }
    fun saveDescription(textToSave: String, capturedVersion: Int) {
        change("Saved how it is read aloud.") { id ->
            a.config.edit { w ->
                if (a.historyVersion != capturedVersion) throw dev.mollikey.core.edit.Refusal("Pending edit discarded after Undo or Redo.")
                val cur = w.buttons.firstOrNull { it.id == id }?.presentation ?: dev.mollikey.core.model.Presentation()
                dev.mollikey.core.edit.ButtonEditing.setPresentation(w, id, cur.text, cur.iconAssetId, cur.imageAssetId, textToSave)
            }
        }
    }
    LaunchedEffect(buttonId, description, a.historyVersion) {
        val capturedVersion = a.historyVersion
        val capturedButtonId = buttonId
        if (description != button.presentation.contentDescription.orEmpty()) {
            kotlinx.coroutines.delay(700)
            if (a.historyVersion == capturedVersion && buttonId == capturedButtonId && description != button.presentation.contentDescription.orEmpty()) {
                saveDescription(description, capturedVersion)
            }
        }
    }
    DisposableEffect(buttonId, a.historyVersion) {
        val capturedVersion = a.historyVersion
        val capturedButtonId = buttonId
        onDispose {
            if (a.historyVersion == capturedVersion && latestButtonId == capturedButtonId && latestDescription != latestSavedDescription) {
                saveDescription(latestDescription, capturedVersion)
            }
        }
    }

    // State variants (D35): what differs while state conditions hold; each field is inherited unless overridden here.
    SectionTitle("States", "What this key shows or does differently while a state is on (for example Shift).")
    button.stateVariants.forEachIndexed { variantIndex, v ->
        val conds = v.conditions
        val title = conds.joinToString(" and ") { "${it.stateId} = ${it.value}" }
        Text("When $title", fontWeight = FontWeight.SemiBold)
        val vp = v.presentation
        vp?.text?.let { Text("\u201C$it\u201D", style = MaterialTheme.typography.bodyMedium) }
        vp?.symbol?.let { sym -> Text("Symbol: ${dev.mollikey.core.model.KeySymbols.spoken(sym) ?: sym}", style = MaterialTheme.typography.bodySmall) }
        (vp?.imageAssetId ?: vp?.iconAssetId)?.let { aid ->
            val assetName = ws.assets.firstOrNull { it.id == aid }?.let { assetTitle(it) } ?: aid
            Text("Media: $assetName", style = MaterialTheme.typography.bodySmall)
        }
        if (v.styleOverride != null) Text("Has its own style overrides", style = MaterialTheme.typography.bodySmall)
        v.bindings.orEmpty().filter { it.trigger.stepDirection == null }.forEach { b ->
            Text("${Describe.trigger(b.trigger)}: ${Describe.effect(ws.effects.firstOrNull { it.id == b.effectId }, { groupTitle(ws, it) }, { id -> ws.keyboards.firstOrNull { k -> k.id == id }?.name ?: id })}", style = MaterialTheme.typography.bodySmall)
        }

        var editingVariant by remember(buttonId, variantIndex) { mutableStateOf<StateVariant?>(null) }
        var variantAction by remember(buttonId, variantIndex) { mutableStateOf<Pair<StateVariant, Trigger>?>(null) }
        var variantSymbol by remember(buttonId, variantIndex) { mutableStateOf<StateVariant?>(null) }
        var variantMedia by remember(buttonId, variantIndex) { mutableStateOf<StateVariant?>(null) }
        var variantStyle by remember(buttonId, variantIndex) { mutableStateOf<StateVariant?>(null) }
        var pickingVariantTrigger by remember(buttonId, variantIndex) { mutableStateOf(false) }
        var editingConditions by remember(buttonId, variantIndex) { mutableStateOf<StateVariant?>(null) }
        val rowName = "when $title, variant ${variantIndex + 1}"
        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            IconAction(Icons.Filled.Edit, "Conditions $rowName") { editingConditions = v }
            IconAction(Icons.Filled.TextFields, "Text $rowName") { editingVariant = v }
            IconAction(Icons.Filled.Star, "Symbol $rowName") { variantSymbol = v }
            IconAction(Icons.Filled.Image, "Media $rowName") { variantMedia = v }
            IconAction(Icons.Filled.Palette, "Style $rowName") { variantStyle = v }
            Box {
                IconAction(Icons.Filled.TouchApp, "Tap $rowName") { pickingVariantTrigger = true }
                DropdownMenu(expanded = pickingVariantTrigger, onDismissRequest = { pickingVariantTrigger = false }) {
                    Trigger.entries.filter { it.stepDirection == null }.forEach { tr ->
                        DropdownMenuItem(text = { Text("${Describe.trigger(tr)}…") }, onClick = {
                            pickingVariantTrigger = false; variantAction = v to tr
                        })
                    }
                }
            }
            if (vp?.text != null) IconAction(Icons.Filled.SettingsBackupRestore, "Reset text $rowName") {
                change("Reset.") { id -> a.config.setVariantPresentation(id, conds, null, vp.iconAssetId, vp.imageAssetId, vp.contentDescription, variantIndex, v) }
            }
            if (vp?.symbol != null) IconAction(Icons.Filled.SettingsBackupRestore, "Reset symbol $rowName") {
                change("Reset.") { id -> a.config.setVariantSymbol(id, conds, null, variantIndex, v) }
            }
            if (vp?.imageAssetId != null || vp?.iconAssetId != null) IconAction(Icons.Filled.SettingsBackupRestore, "Reset media $rowName") {
                change("Reset.") { id -> a.config.setVariantPresentation(id, conds, vp.text, null, null, vp.contentDescription, variantIndex, v) }
            }
            v.bindings.orEmpty().filter { it.trigger.stepDirection == null }.forEach { b ->
                IconAction(Icons.Filled.SettingsBackupRestore, "Reset ${Describe.trigger(b.trigger).lowercase()} $rowName") {
                    change("Reset.") { id -> a.config.setVariantBinding(id, conds, b.trigger, null, variantIndex, v) }
                }
            }
            if (v.styleOverride != null) IconAction(Icons.Filled.SettingsBackupRestore, "Reset look $rowName") { change("Reset.") { id -> a.config.setVariantStyleOverride(id, conds, null, variantIndex, v) } }
            IconAction(Icons.Filled.RemoveCircleOutline, "Remove $rowName") { change("Removed.") { id -> a.config.removeStateVariant(id, conds, variantIndex, v) } }
        }
        MoreSettings("Stepped drags") {
            key(buttonId, variantIndex) {
                GestureBindingRows(ws, v.bindings.orEmpty().filter { it.trigger.stepDirection != null },
                    Trigger.entries.filter { it.stepDirection != null }, inherited = button.bindings,
                    onRemove = { trigger -> change("Reset.") { id -> a.config.setVariantBinding(id, conds, trigger, null, variantIndex, v) } },
                ) { trigger, effect, distance ->
                    change("Gesture saved.") { id -> a.config.setVariantBinding(id, conds, trigger, effect, variantIndex, v, distance) }
                }
            }
        }
        editingConditions?.let { selected ->
            VariantConditionsDialog(ws, selected.conditions, onDismiss = { editingConditions = null }) { conditions ->
                editingConditions = null; change("Saved.") { id -> a.config.setVariantConditions(id, selected.conditions, conditions, variantIndex, selected) }
            }
        }
        editingVariant?.let { selected ->
            val selectedTitle = selected.conditions.joinToString(" and ") { "${it.stateId} = ${it.value}" }
            VariantTextDialog(selectedTitle, selected.presentation, onDismiss = { editingVariant = null }) { text, d ->
                editingVariant = null
                change("Saved.") { id -> a.config.setVariantPresentation(id, selected.conditions, text,
                    selected.presentation?.iconAssetId, selected.presentation?.imageAssetId, d, variantIndex, selected) }
            }
        }
        variantAction?.let { (selected, trig) ->
            val selectedTitle = selected.conditions.joinToString(" and ") { "${it.stateId} = ${it.value}" }
            EffectDialog("${Describe.trigger(trig)} when $selectedTitle", selected.bindings.orEmpty().firstOrNull { it.trigger == trig }?.let { b -> ws.effects.firstOrNull { it.id == b.effectId } },
                ws, onDismiss = { variantAction = null }) { effect ->
                variantAction = null
                change("Saved.") { id -> a.config.setVariantBinding(id, selected.conditions, trig, effect, variantIndex, selected) }
            }
        }
        variantSymbol?.let { selected ->
            AlertDialog(onDismissRequest = { variantSymbol = null }, title = { Text("Variant symbol") },
                text = {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(selected = selected.presentation?.symbol == null, onClick = {
                            variantSymbol = null; change("Symbol cleared.") { id -> a.config.setVariantSymbol(id, selected.conditions, null, variantIndex, selected) }
                        }, label = { Text("None") }, modifier = Modifier.heightIn(min = 48.dp))
                        dev.mollikey.core.model.KeySymbols.all.forEach { (name, said) ->
                            val symVec = SymbolIcons.vector(name) ?: return@forEach
                            IconButton(onClick = {
                                variantSymbol = null; change("Symbol saved.") { id -> a.config.setVariantSymbol(id, selected.conditions, name, variantIndex, selected) }
                            }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = "Variant symbol $said" }) { Icon(symVec, contentDescription = null) }
                        }
                    }
                },
                confirmButton = {}, dismissButton = { TextButton(onClick = { variantSymbol = null }) { Text("Cancel") } })
        }
        variantMedia?.let { selected ->
            val selectedTitle = selected.conditions.joinToString(" and ") { "${it.stateId} = ${it.value}" }
            val imageAssets = ws.assets.filter { it.type != dev.mollikey.core.model.AssetType.AUDIO }
            AlertDialog(onDismissRequest = { variantMedia = null }, title = { Text("Media when $selectedTitle") },
                text = {
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        NavRow("None", "Inherit base picture") {
                            variantMedia = null
                            val p = selected.presentation
                            change("Media cleared.") { id -> a.config.setVariantPresentation(id, selected.conditions, p?.text, null, null, p?.contentDescription, variantIndex, selected) }
                        }
                        imageAssets.forEach { asset ->
                            NavRow(assetTitle(asset), asset.type.name.lowercase()) {
                                variantMedia = null
                                val p = selected.presentation
                                val iconId = if (asset.type == dev.mollikey.core.model.AssetType.ICON) asset.id else null
                                val imgId = if (asset.type == dev.mollikey.core.model.AssetType.IMAGE) asset.id else null
                                change("Media saved.") { id -> a.config.setVariantPresentation(id, selected.conditions, p?.text, iconId, imgId, p?.contentDescription, variantIndex, selected) }
                            }
                        }
                    }
                },
                confirmButton = {}, dismissButton = { TextButton(onClick = { variantMedia = null }) { Text("Cancel") } })
        }
        variantStyle?.let { selected ->
            val selectedTitle = selected.conditions.joinToString(" and ") { "${it.stateId} = ${it.value}" }
            StyleOverrideDialog("Style when $selectedTitle", selected.styleOverride,
                unset = "inherited from key", setHere = "set in this state",
                onDismiss = { variantStyle = null },
                onReset = { change("Variant look reset.") { id -> a.config.setVariantStyleOverride(id, selected.conditions, null, variantIndex, selected) } },
                onSave = { props ->
                    variantStyle = null
                    change("Variant style saved.") { id -> a.config.setVariantStyleOverride(id, selected.conditions, props, variantIndex, selected) }
                })
        }
    }
    var addingVariant by remember(buttonId) { mutableStateOf(false) }
    if (ws.states.isNotEmpty()) CompactIconTextButton(Icons.Filled.Add, "State", "Show something else in a state") { addingVariant = true }
    if (addingVariant) NewVariantDialog(ws, onDismiss = { addingVariant = false }) { conditions, text, symbol, colour ->
        addingVariant = false; change("Saved.") { id ->
            val pres = Presentation(text = text, symbol = symbol).takeIf { it != Presentation() }
            val style = colour?.let { StyleProperties(background = it) }
            a.config.addStateVariant(id, StateVariant(conditions.first(), conditions.drop(1), presentation = pres, styleOverride = style))
        }
    }

    // Look, feedback and timing: the group's and keyboard's, unless set for this key (D47).
    fun clear(change: (Button) -> Button, done: String) = a.perform(done) { a.config.edit { w -> w.copy(buttons = w.buttons.map { if (it.id == buttonId) change(it) else it }) } }
    val parent = if (ctx != null) "the group" else "its group"

    fun override(c: (StyleProperties) -> StyleProperties) = change("Colour saved.") { id ->
        a.config.setButtonStyleOverride(id, c(a.draft?.workspace?.buttons?.firstOrNull { it.id == id }?.styleOverride ?: StyleProperties()))
    }
    val profileUsage by produceState<StyleUsage?>(null, ws, button.styleProfileId) {
        value = button.styleProfileId?.let { pid -> withContext(Dispatchers.Default) { a.config.styleUsage(pid) } }
    }
    var editingProfile by remember(buttonId) { mutableStateOf<String?>(null) }
    var fullStyleOverride by remember(buttonId) { mutableStateOf(false) }
    val ownStyle = (button.styleOverride ?: StyleProperties()) != StyleProperties()
    val lookSet = button.styleProfileId != null || ownStyle
    if (placementBackground != null) Text(
        "This position uses ${colourName(placementBackground)}. Change it under Select keys in the group.",
        style = MaterialTheme.typography.bodySmall,
    )
    val lookValue = if (lookSet) listOfNotNull(button.styleProfileId?.let { "Style “${profileName(ws, it)}”" }, if (ownStyle) "its own style overrides" else null)
        .joinToString(" with ").ifEmpty { "Its own look" } else "The usual look"
    Cascaded(if (placementBackground == null) "Look" else "Key definition look", lookValue,
        sourceWords(ws, explain["style.background"]), "this key", parent, setHere = lookSet,
        useParentLabel = if (placementBackground == null) "Use $parent's setting" else "Reset definition look",
        onUseParent = { clear({ it.copy(styleProfileId = null, styleOverride = null) },
            if (placementBackground == null) "The look follows the group again." else "Key definition look reset.") }) {
        ColorRow(if (placementBackground == null) "Key colour" else "Definition colour", button.styleOverride?.background, explain["style.background"]) { c -> override { it.copy(background = c) } }
        ColorRow("Text colour", button.styleOverride?.foreground, explain["style.foreground"]) { c -> override { it.copy(foreground = c) } }
        CompactIconTextButton(Icons.Filled.Tune, "Full style override…", "Text size, weight, corner radius, border, padding") { fullStyleOverride = true }
        if (fullStyleOverride) {
            StyleOverrideDialog("Key style overrides", button.styleOverride, explain = explain,
                unset = "inherited", setHere = "set on this key",
                onDismiss = { fullStyleOverride = false },
                onReset = { clear({ it.copy(styleOverride = null) }, "Key style overrides cleared.") },
                onSave = { props ->
                    fullStyleOverride = false
                    change("Style overrides saved.") { id -> a.config.setButtonStyleOverride(id, props) }
                })
        }
        StyleReference("Shared style", ws, button.styleProfileId, profileUsage, noneLabel = "None: the look comes from the group, keyboard and theme.",
            onChoose = { pid -> change("Style chosen.") { id -> a.config.setButtonStyleProfile(id, pid) } },
            onEditShared = { editingProfile = it },
            onDetach = { change("This key now has its own copy of the style.") { id -> a.config.detachStyle(StyleUser.OfButton(id)) } },
            onCreateAndUse = { name -> change("Created and chose $name.") { id ->
                when (val c = a.config.createStyleProfile(name)) { is EditResult.Applied -> a.config.setButtonStyleProfile(id, c.createdId); else -> c }
            } }, isReadOnly = { id -> a.readOnly.has(dev.mollikey.core.model.Kind.STYLE_PROFILE, id) })
    }
    editingProfile?.let { pid ->
        val u by produceState<StyleUsage?>(null, ws, pid) { value = withContext(Dispatchers.Default) { a.config.styleUsage(pid) } }
        StyleProfileDialog(ws, pid, u, onDismiss = { editingProfile = null },
            onRename = { n -> a.perform("Style renamed.") { a.config.renameStyleProfile(pid, n) } },
            onSave = { look, props -> a.perform("Shared style saved.") { a.config.setStyleProfileLook(pid, look, props) } })
    }

    val fbUsages by produceState<Map<String, FeedbackUsage>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { a.config.feedbackUsages() } }
    var editingSharedFeedback by remember(buttonId) { mutableStateOf<String?>(null) }
    var feedbackOpen by remember(buttonId) { mutableStateOf(false) }
    val feedbackSet = button.feedbackOverride != null || button.feedbackProfileId != null
    val fx = ctx?.key?.feedback
    val feedbackValue = fx?.let { "Vibration ${if (it.haptic) "on" else "off"}, sound ${if (it.sound) "on" else "off"}, speech ${if (it.speak) "on" else "off"}" } ?: "The usual feedback"
    Cascaded("Feedback", feedbackValue, sourceWords(ws, explain["feedback.haptic"]), "this key", parent, setHere = feedbackSet,
        onUseParent = { clear({ it.copy(feedbackProfileId = null, feedbackOverride = null) }, "Feedback follows the group again.") }) {
        CompactIconTextButton(Icons.Filled.Edit, "This key", if (button.feedbackOverride != null) "Change this key's own settings" else "Settings for this key only") { feedbackOpen = true }
        FeedbackReference("Shared feedback", ws, button.feedbackProfileId, button.feedbackProfileId?.let { fbUsages[it] },
            noneLabel = "None: it follows its group and keyboard.",
            onChoose = { pid -> change("Feedback chosen.") { id -> a.config.setFeedbackProfileFor(FeedbackUser.OfButton(id), pid) } },
            onEditShared = { editingSharedFeedback = it },
            onDetach = { change("This key now has its own copy.") { id -> a.config.detachFeedback(FeedbackUser.OfButton(id)) } },
            onCreateAndUse = { n -> change("Created and chose $n.") { id ->
                when (val c = a.config.createFeedbackProfile(n)) { is EditResult.Applied -> a.config.setFeedbackProfileFor(FeedbackUser.OfButton(id), c.createdId); else -> c } } }, isReadOnly = { id -> a.readOnly.has(dev.mollikey.core.model.Kind.FEEDBACK_PROFILE, id) })
    }
    if (feedbackOpen) FeedbackSettingsDialog("Feedback for this key", ws, button.feedbackOverride ?: FeedbackProfile(),
        "Only what you set here differs; everything else follows the group and keyboard.", "Save", onDismiss = { feedbackOpen = false },
        onSave = { f -> feedbackOpen = false; change("Feedback saved.") { id -> a.config.setButtonFeedbackOverride(id, f) } })
    editingSharedFeedback?.let { pid ->
        ws.feedbackProfiles.firstOrNull { it.id == pid }?.let { p ->
            FeedbackSettingsDialog("Shared feedback “${p.name ?: p.id}”", ws, p, describeFeedbackUsage(fbUsages[pid]) + ". Saving changes it everywhere it is used.",
                "Save", onDismiss = { editingSharedFeedback = null },
                onSave = { f -> editingSharedFeedback = null; a.perform("Shared feedback saved.") { a.config.setFeedbackProfileSettings(pid, f) } },
                onRename = { n -> a.perform("Renamed.") { a.config.renameFeedbackProfile(pid, n) } })
        }
    }

    var keyTiming by remember(buttonId) { mutableStateOf(false) }
    Cascaded("Timing", ctx?.key?.timing?.let { "Long press after ${it.longPressMs} ms" } ?: "The usual timing",
        sourceWords(ws, explain["interaction.longPressMs"]), "this key", parent, setHere = button.interaction != null,
        onUseParent = { clear({ it.copy(interaction = null) }, "Timing follows the group again.") }) {
        CompactIconTextButton(Icons.Filled.Edit, "Timing", "Timing for this key") { keyTiming = true }
    }
    if (keyTiming) TimingDialog("Timing for this key", button.interaction, "its group and keyboard", onDismiss = { keyTiming = false }) { t ->
        keyTiming = false; change("Timing saved.") { id -> a.config.setInteractionTiming(TimingTarget.OfButton(id), t) }
    }
}
