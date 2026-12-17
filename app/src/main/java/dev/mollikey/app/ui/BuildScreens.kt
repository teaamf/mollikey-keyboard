package dev.mollikey.app.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.mollikey.core.assets.KeyboardArchive
import dev.mollikey.core.config.ActiveConfiguration
import dev.mollikey.core.config.ImportResult
import dev.mollikey.core.edit.CreationFlows
import dev.mollikey.core.edit.KeyAction
import dev.mollikey.core.model.Keyboard
import dev.mollikey.core.model.Kind
import dev.mollikey.core.model.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// --- Keyboards: the root of everything you build ----------------------------------------------------------------

/**
 * Your keyboards (D45): the one list of keyboards in the app. Setting MolliKey up appears here only until it is done;
 * installed keyboards show their source, and shipped keyboards are folded away as examples.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeyboardsHome(a: Authoring, ws: Workspace, go: (Route) -> Unit) {
    val ime = rememberImeStatus()
    var refresh by remember { mutableIntStateOf(0) }
    val active by activeKeyboard(a, refresh)
    val keyboard = active?.bundle?.keyboard(a.repo.selectedKeyboardId)
    val selected = keyboard?.id
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        SetupCard()
        active?.takeIf { it.activePointerUnreadable }?.let {
            Text(if (it.generation == null) "Could not read the active configuration. MolliKey loaded its built-in keyboards."
                else "Could not read the active configuration. MolliKey is using a previously verified configuration.",
                color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { refresh++ }, modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) { Text("Check active configuration again") }
        }
        keyboard?.let { loaded ->
            SectionTitle(if (ime.ready) "You type with" else "Chosen keyboard")
            val name = readable(loaded.name, loaded.id)
            if (ws.keyboards.any { it.id == loaded.id }) {
                NavRow(name, leading = { Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary) }) {
                    go(Route.Keyboard(loaded.id))
                }
            } else Text(name, Modifier.padding(vertical = 8.dp))
        }
        ScreenHeader("Your keyboards", null, onBack = null)
        MineThenBuiltIn(ws.keyboards, { a.isBuiltInKeyboardExample(it.id) }, mineTitle = null, emptyMine = "None yet",
            newItem = { FlowRow { NewItemRow("New keyboard") { go(Route.NewKeyboard) }; ImportRow(a) } }) { k ->
            val inUse = selected == k.id
            // The keyboard you type with carries a tick; the others a keyboard symbol. No sentence needed.
            NavRow(k.name ?: k.id, keyboardListDetail(ws, k), leading = {
                if (inUse) Icon(Icons.Filled.CheckCircle, contentDescription = if (ime.ready) "You type with this" else "Chosen", tint = MaterialTheme.colorScheme.primary)
                else Icon(Icons.Filled.Keyboard, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }) { go(Route.Keyboard(k.id)) }
        }
        // Device state, not something you build: kept apart from keyboards and the Library (D48).
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        // D62: set once for every keyboard (key height, feedback, timing).
        NavRow("Settings", "Keys ${(ws.app.keyHeightDp ?: dev.mollikey.core.resolve.KeyHeightResolver.DEFAULT_DP).toInt()} dp",
            leading = { Icon(Icons.Filled.Settings, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }) { go(Route.Settings) }
        NavRow("Phone services", leading = { Icon(Icons.Filled.PhoneAndroid, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }) { go(Route.DeviceServices) }
    }
}

private fun keyboardListDetail(ws: Workspace, keyboard: Keyboard): String {
    val groups = plural(keyboard.groupIds.size, "group")
    val pack = packOf(ws, Kind.KEYBOARD, keyboard.id)
    return if (pack == null) groups else "$groups · From $pack"
}

/** The same compiled fallback policy the IME uses, including an unset or removed preference. */
@Composable
internal fun effectiveKeyboard(a: Authoring): State<String?> {
    val active by activeKeyboard(a)
    return rememberUpdatedState(active?.bundle?.keyboard(a.repo.selectedKeyboardId)?.id)
}

@Composable
private fun activeKeyboard(a: Authoring, refresh: Int = 0): State<ActiveConfiguration?> = produceState(null, a.draft, a.live, refresh) {
    value = withContext(Dispatchers.Default) { a.config.active() }
}

/** Turning MolliKey on and choosing it: shown until both are done, then gone. */
@Composable
private fun SetupCard() {
    if (androidx.compose.ui.platform.LocalInspectionMode.current) return
    val context = LocalContext.current
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    var enabled by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(true) }
    fun refresh() {
        enabled = imm.enabledInputMethodList.any { it.packageName == context.packageName }
        selected = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.startsWith(context.packageName) == true
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) refresh() }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    if (enabled && selected) {
        var trying by remember { mutableStateOf(false) }
        var sample by remember { mutableStateOf("") }
        Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("MolliKey is active", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { trying = !trying }, modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) { Text(if (trying) "Hide" else "Try typing") }
                }
                if (trying) {
                    OutlinedTextField(sample, { sample = it }, label = { Text("Try typing with MolliKey") },
                        leadingIcon = { Icon(Icons.Filled.Keyboard, contentDescription = null) },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, end = 8.dp))
                }
            }
        }
        return
    }
    // Two steps, each one button; the step in hand is the one shown. What MolliKey promises waits behind its symbol.
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (!enabled) "1/2" else "2/2", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { contentDescription = if (!enabled) "Step 1 of 2" else "Step 2 of 2" })
            Spacer(Modifier.width(12.dp))
            if (!enabled) Button(onClick = { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) {
                Icon(Icons.Filled.Keyboard, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Turn on")
            } else Button(onClick = { imm.showInputMethodPicker() },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) {
                Icon(Icons.Filled.Keyboard, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Choose")
            }
            Spacer(Modifier.weight(1f))
            Icon(Icons.Filled.WifiOff, contentDescription = "Offline", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Info((if (!enabled) "Turn MolliKey on in Android's keyboard settings, then choose it as the keyboard you type with. "
                else "Choose MolliKey as the keyboard you type with. ") +
                "MolliKey works offline: it has no internet permission and never records what you type.", "Set up")
        }
    }
}

/** Validate and save a keyboard import, then request normal automatic publication. Pack files open their offer first. */
@Composable
private fun ImportRow(a: Authoring) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val zipLimit = dev.mollikey.core.edit.PackArchive.MAX_BYTES.toInt()
            val jsonLimit = dev.mollikey.core.config.ConfigurationService.MAX_CONFIG_BYTES
            val bytes = withContext(Dispatchers.IO) {
                readImportLimited(context, uri, zipLimit, jsonLimit)
            } ?: return@launch run { a.say("Could not import: the file is unreadable or too large.") }
            // One Import for every MolliKey file: a pack installs as a pack (D55).
            if (dev.mollikey.core.edit.PackArchive.isPack(bytes)) return@launch offerPack(a, bytes)   // shown first, like every pack route
            when (val r = a.saveDraft({ a.config.importKeyboardArchive(bytes) }) { (it as? ImportResult.Imported)?.state }) {
                is ImportResult.Imported -> a.say("Imported “${r.keyboardId}”.")
                is ImportResult.Rejected -> a.say("Not imported: " + (r.problems + (r.report?.errors?.take(3)?.map { it.message } ?: emptyList())).joinToString("; "))
                is ImportResult.Unavailable -> a.say("Not imported. ${r.message}", failure = true)
            }
        }
    }
    CompactIconTextButton(Icons.Filled.FileOpen, "Import", "Import a keyboard from a file") {
        importer.launch(arrayOf("application/octet-stream", "application/zip", "application/json", "text/plain"))
    }
}

/** The create-new row at the end of a list, where the new item will appear (DI092). */
@Composable
internal fun NewItemRow(text: String, onClick: () -> Unit) = CompactIconTextButton(Icons.Filled.Add, text, onClick = onClick)

/** The author's own objects first; built-in ones folded under one row as examples. */
@Composable
internal fun <T> MineThenBuiltIn(items: List<T>, isBuiltIn: (T) -> Boolean, mineTitle: String? = "Yours", emptyMine: String,
                                 newItem: (@Composable () -> Unit)? = null, row: @Composable (T) -> Unit) {
    val (builtIn, mine) = items.partition(isBuiltIn)
    mineTitle?.let { SectionTitle(it) }
    if (mine.isEmpty()) Text(emptyMine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
    mine.forEach { row(it) }
    newItem?.invoke()
    if (builtIn.isNotEmpty()) {
        var open by remember { mutableStateOf(false) }
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(open, role = Role.Button) { open = !open }.padding(vertical = 8.dp)
            .semantics { contentDescription = "Built-in examples, ${builtIn.size}" }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Inventory2, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Built-in (${builtIn.size})", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            Text("Editable", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = if (open) "Hide" else "Show", tint = MaterialTheme.colorScheme.primary)
        }
        if (open) builtIn.forEach { row(it) }
    }
}

// --- Library lists of the parts ----------------------------------------------------------------------------------

@Composable
internal fun KeysLibrary(a: Authoring, ws: Workspace, go: (Route) -> Unit) {
    var query by remember { mutableStateOf("") }
    val placed = remember(ws) { groupsByKey(ws) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenHeader("Keys", "Keys you make here can be put in any number of groups.", onBack = null)
        OutlinedTextField(query, { query = it }, label = { Text("Find") }, leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            val shown = ws.buttons.filter { b -> query.isBlank() || listOfNotNull(b.name, b.presentation.text, b.presentation.contentDescription).any { it.contains(query, true) } }
            MineThenBuiltIn(shown, { it.id in a.builtIn.buttons }, emptyMine = if (query.isBlank()) "None yet" else "No match",
                newItem = { NewItemRow("New key") { go(Route.NewKey()) } }) { b ->
                val n = placed[b.id]?.size ?: 0
                NavRow(keyTitle(b), tapSummary(ws, b) + if (n == 0) " · unused" else "") { go(Route.Key(b.id)) }
            }
        }
    }
}

@Composable
internal fun GroupsLibrary(a: Authoring, ws: Workspace, go: (Route) -> Unit) {
    val popups by produceState<Set<String>>(emptySet(), ws) { value = withContext(Dispatchers.Default) { a.config.popupOnlyGroups() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ScreenHeader("Groups", "A group is a grid of keys. It can be used in any number of keyboards.", onBack = null)
        MineThenBuiltIn(ws.groups.filter { it.id !in popups || it.id !in a.builtIn.groups }, { it.id in a.builtIn.groups }, emptyMine = "None yet",
            newItem = { NewItemRow("New group") { go(Route.NewGroup()) } }) { g ->
            val boards = ws.keyboards.count { g.id in it.groupIds }
            NavRow(groupTitle(ws, g.id), plural(g.placements.size, "key") + if (boards == 0) " · unused" else "") { go(Route.Group(g.id)) }
        }
        if (ws.groupVariants.isNotEmpty()) {
            SectionTitle("Language versions")
            ws.groupVariants.forEach { v ->
                NavRow(groupTitle(ws, v.id), "Based on ${groupTitle(ws, v.baseGroupId)}") { go(Route.Group(v.id)) }
            }
        }
    }
}

// --- New key / group / keyboard ----------------------------------------------------------------------------------

/** New key: what it shows and what it does. Its look and feedback come from where it is used. */
@Composable
internal fun NewKeyScreen(a: Authoring, ws: Workspace, placeAt: Spot?, back: () -> Unit, opened: (Route) -> Unit) {
    var label by remember { mutableStateOf("") }
    var action by remember { mutableStateOf<KeyAction>(KeyAction.TypeText("")) }
    var typedOwn by remember { mutableStateOf(false) }
    // "Type text" (and "Say words") follow the label until the author writes something else there.
    val shown = when (val c = action) {
        is KeyAction.TypeText -> if (typedOwn) c else KeyAction.TypeText(label)
        is KeyAction.SayAloud -> if (typedOwn) c else KeyAction.SayAloud(label)
        else -> c
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenHeader("New key", placeAt?.let { "Goes into ${groupTitle(ws, it.groupId)}, row ${it.row + 1}, column ${it.column + 1}" }, onBack = null)
        OutlinedTextField(label, { label = it }, label = { Text("Label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        SectionTitle("On tap")
        ActionForm(a, ws, shown, label) { c ->
            typedOwn = when (c) { is KeyAction.TypeText -> c.text != label && action is KeyAction.TypeText; is KeyAction.SayAloud -> c.text != label && action is KeyAction.SayAloud; else -> false }
            action = c
        }
        CreateButton(if (label.isBlank()) "Give the key a label." else if (!shown.ready) "Finish what it does." else null, a.busy) {
            if (placeAt == null) a.create("Created the key “$label”.", { w -> CreationFlows.newKey(w, label, shown) }) { id -> opened(Route.Key(id)) }
            else a.create("Created “$label” and put it in ${groupTitle(ws, placeAt.groupId)}.",
                { w -> CreationFlows.newKeyAt(w, label, shown, placeAt.groupId, placeAt.row, placeAt.column) }) { back() }
        }
    }
}

/**
 * D73 (owner, 24 October): a recorded-voice key in a few taps, for families recording their voice for someone who
 * uses the board. The recorder opens at once; one Words field is both the key's label and what is typed when the app
 * refuses recordings; "Play it on this phone" (on by default) lets the person pressing hear it as it is sent.
 */
@Composable
internal fun VoiceKeyScreen(a: Authoring, ws: Workspace, placeAt: Spot?, back: () -> Unit, opened: (Route) -> Unit) {
    var assetId by remember { mutableStateOf<String?>(null) }
    var words by remember { mutableStateOf("") }
    var playHere by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenHeader("Voice", null, onBack = null)
        MediaChoice(a, ws, dev.mollikey.core.model.AssetType.AUDIO, assetId, startRecording = true) { assetId = it }
        OutlinedTextField(words, { words = it }, label = { Text("Words") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            .semantics { contentDescription = "Words: the key's label, typed when the app takes no recordings" })
        PlayHereSwitch(playHere) { playHere = it }
        val action = KeyAction.SendRecording(assetId, words.trim(), playHere)
        CreateButton(if (assetId == null) "Record first." else if (words.isBlank()) "Add the words." else null, a.busy) {
            val label = words.trim()
            if (placeAt == null) a.create("Created the key “$label”.", { w -> CreationFlows.newKey(w, label, action) }) { id -> opened(Route.Key(id)) }
            else a.create("Created “$label” and put it in ${groupTitle(ws, placeAt.groupId)}.",
                { w -> CreationFlows.newKeyAt(w, label, action, placeAt.groupId, placeAt.row, placeAt.column) }) { back() }
        }
    }
}

/** The one Create button: enabled when ready; otherwise its reason waits behind an ⓘ beside it (D52). */
@Composable
internal fun CreateButton(missing: String?, busy: Boolean, onCreate: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(enabled = missing == null && !busy, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp), onClick = onCreate) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Create")
        }
        if (missing != null) Info(missing, "Create")
    }
}

/** Grid sizes people pick from, instead of typing numbers; any other size is one step further. */
private val GRID_PRESETS = listOf(2 to 2, 2 to 3, 3 to 3, 3 to 4, 4 to 5, 4 to 10)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GridSizeChooser(rows: Int, columns: Int, onChange: (Int, Int) -> Unit) {
    var other by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        GRID_PRESETS.forEach { (r, c) -> FilterChip(selected = rows == r && columns == c, onClick = { onChange(r, c) }, label = { Text("$r × $c") }, modifier = Modifier.heightIn(min = 48.dp)) }
        FilterChip(selected = (rows to columns) !in GRID_PRESETS, onClick = { other = true }, label = { Text("Other") }, modifier = Modifier.heightIn(min = 48.dp))
    }
    if (other) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Typed in place (never a dialog over a dialog); a number that isn't one yet just waits.
        var r by remember { mutableStateOf(rows.toString()) }
        var c by remember { mutableStateOf(columns.toString()) }
        OutlinedTextField(r, { r = it; it.trim().toIntOrNull()?.takeIf { n -> n > 0 }?.let { n -> onChange(n, columns) } },
            label = { Text("Rows") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(c, { c = it; it.trim().toIntOrNull()?.takeIf { n -> n > 0 }?.let { n -> onChange(rows, n) } },
            label = { Text("Columns") }, singleLine = true, modifier = Modifier.weight(1f))
    }
}

/** A group's first key: a new one (it types its label) by default; "one you already have" is a secondary choice. */
@Composable
private fun FirstKeyField(a: Authoring, ws: Workspace, onChange: (CreationFlows.KeyChoice?) -> Unit) {
    var label by remember { mutableStateOf("") }
    var existing by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(label, existing) {
        onChange(existing?.let { CreationFlows.KeyChoice.Existing(it) } ?: label.takeIf { it.isNotBlank() }?.let { CreationFlows.KeyChoice.New(it, KeyAction.TypeText(it)) })
    }
    val e = existing
    if (e == null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(label, { label = it }, label = { Text("First key") }, singleLine = true, modifier = Modifier.weight(1f))
            // Or one you already have: the list symbol opens the picker.
            IconAction(Icons.AutoMirrored.Filled.LibraryBooks, "Use a key you already have") { picking = true }
        }
    } else Row(verticalAlignment = Alignment.CenterVertically) {
        Text("“${keyTitle(ws, e)}”", modifier = Modifier.weight(1f))
        IconAction(Icons.Filled.Close, "Make a new one instead") { existing = null }
    }
    if (picking) KeyPicker(a, ws, "Its first key", onDismiss = { picking = false }) { existing = it; picking = false }
}

/** Pick one existing key: yours first, searchable. */
@Composable
internal fun KeyPicker(a: Authoring, ws: Workspace, title: String, extra: (@Composable () -> Unit)? = null, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = {
            Column {
                extra?.invoke()
                OutlinedTextField(query, { query = it }, label = { Text("Find") }, leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    val shown = ws.buttons.filter { b -> query.isBlank() || listOfNotNull(b.name, b.presentation.text, b.presentation.contentDescription).any { it.contains(query, true) } }
                    MineThenBuiltIn(shown, { it.id in a.builtIn.buttons }, emptyMine = "None yet") { b -> NavRow(keyTitle(b), tapSummary(ws, b)) { onPick(b.id) } }
                }
            }
        })
}

/** New group: a name and its first key. It opens as a 3 × 4 grid, ready for more keys; its size changes there. */
@Composable
internal fun NewGroupScreen(a: Authoring, ws: Workspace, forKeyboard: String?, back: () -> Unit, opened: (Route) -> Unit) {
    var name by remember { mutableStateOf("") }
    var first by remember { mutableStateOf<CreationFlows.KeyChoice?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenHeader("New group", "A grid of keys (for example Food or Numbers)" + (forKeyboard?.let { ", in ${keyboardTitle(ws, it)}" } ?: "") + ". It starts with its first key.", onBack = null)
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        FirstKeyField(a, ws) { first = it }
        val f = first
        CreateButton(if (name.isBlank()) "Give the group a name." else if (f == null) "Give it a first key." else null, a.busy) {
            a.create("Created the group “$name”.", { w ->
                CreationFlows.newGroup(w, name, 3, 4, f!!).let { (w2, gid) ->
                    (if (forKeyboard != null) dev.mollikey.core.edit.KeyboardEditing.addGroup(w2, forKeyboard, gid) else w2) to gid }
            }) { id -> opened(Route.Group(id)) }
        }
    }
}

/** Where a new keyboard starts (D46): blank, a ready-made template, or a copy of one you have. */
private sealed class Start {
    data object Blank : Start()
    data class FromTemplate(val t: CreationFlows.Template) : Start()
    data class CopyOf(val keyboardId: String?) : Start()
}

/**
 * New keyboard: a name and where it starts. Blank asks for its first key (or a group you already have); a template
 * builds a ready grid of new keys; a copy is your own version of any keyboard, built-in ones included.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewKeyboardScreen(a: Authoring, ws: Workspace, opened: (Route) -> Unit) {
    var name by remember { mutableStateOf("") }
    var start by remember { mutableStateOf<Start>(Start.Blank) }
    var first by remember { mutableStateOf<CreationFlows.KeyChoice?>(null) }
    var existing by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<String?>(null) }   // "group" or "keyboard"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenHeader("New keyboard", null, onBack = null)
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        SectionTitle("Start from")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = start is Start.Blank, onClick = { start = Start.Blank }, label = { Text("Blank") }, modifier = Modifier.heightIn(min = 48.dp))
            CreationFlows.Template.entries.forEach { t -> FilterChip(selected = (start as? Start.FromTemplate)?.t == t, onClick = { start = Start.FromTemplate(t) }, label = { Text(t.title) }, modifier = Modifier.heightIn(min = 48.dp)) }
            FilterChip(selected = start is Start.CopyOf, onClick = { picking = "keyboard" }, label = { Text("Copy of…") }, modifier = Modifier.heightIn(min = 48.dp))
        }
        when (val st = start) {
            Start.Blank -> {
                val e = existing
                if (e == null) {
                    FirstKeyField(a, ws) { first = it }
                    CompactIconTextButton(Icons.AutoMirrored.Filled.LibraryBooks, "Use a group", "Start from a group you already have") { picking = "group" }
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("“${groupTitle(ws, e)}”", modifier = Modifier.weight(1f))
                    IconAction(Icons.Filled.Close, "Make a new one instead") { existing = null }
                }
            }
            is Start.FromTemplate -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(st.t.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f)); Info(st.t.about + ". Every key is new and yours to change.", st.t.title)
            }
            is Start.CopyOf -> Text(st.keyboardId?.let { "\u29C9 ${keyboardTitle(ws, it)}" } ?: "", style = MaterialTheme.typography.bodyMedium)
        }
        picking?.let { what ->
            AlertDialog(onDismissRequest = { picking = null }, confirmButton = {}, title = { Text(if (what == "group") "Start from a group" else "Copy which keyboard?") },
                dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel") } },
                text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    if (what == "group") MineThenBuiltIn(ws.groups, { it.id in a.builtIn.groups }, emptyMine = "None yet") { g ->
                        NavRow(groupTitle(ws, g.id), plural(g.placements.size, "key")) { existing = g.id; picking = null }
                    } else {
                        MineThenBuiltIn(ws.keyboards, { a.isBuiltInKeyboardExample(it.id) }, emptyMine = "None yet",
                            mineTitle = "Yours".takeIf { a.readOnly.keyboards.isEmpty() }) { k ->
                            NavRow(k.name ?: k.id, keyboardListDetail(ws, k)) {
                                start = Start.CopyOf(k.id)
                                if (name.isBlank()) name = "My ${k.name ?: k.id}"
                                picking = null
                            }
                        }
                    }
                } })
        }
        val ready = name.isNotBlank() && when (val st = start) {
            Start.Blank -> existing != null || first != null
            is Start.FromTemplate -> true
            is Start.CopyOf -> st.keyboardId != null
        }
        CreateButton(if (ready) null else when {
            name.isBlank() -> "Give the keyboard a name."
            start is Start.Blank -> "Give it a first key, or start from a group you have."
            else -> "Choose the keyboard to copy."
        }, a.busy) {
            val st = start
            a.create("Created the keyboard “$name”.", { w ->
                when (st) {
                    // A built-in group may need states (Shift, for example); a new keyboard declares what its first group needs.
                    Start.Blank -> CreationFlows.newKeyboard(w, name, existing?.let { CreationFlows.GroupChoice.Existing(it) }
                        ?: CreationFlows.GroupChoice.New("Main", 3, 4, first!!), declareNeededStates = true)
                    is Start.FromTemplate -> CreationFlows.newKeyboardFromTemplate(w, name, st.t)
                    is Start.CopyOf -> dev.mollikey.core.edit.Copying.copyKeyboard(w, st.keyboardId!!, name)
                }
            }) { id -> opened(Route.Keyboard(id)) }
        }
    }
}
