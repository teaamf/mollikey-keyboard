package dev.mollikey.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import dev.mollikey.core.config.ArchiveExport
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.edit.Copying
import dev.mollikey.core.edit.Deleting
import dev.mollikey.core.edit.FeedbackUsage
import dev.mollikey.core.edit.Wayfinding
import dev.mollikey.core.edit.FeedbackUser
import dev.mollikey.core.edit.LanguageUsage
import dev.mollikey.core.edit.StyleUsage
import dev.mollikey.core.edit.StyleUser
import dev.mollikey.core.edit.TimingTarget
import dev.mollikey.core.model.Keyboard
import dev.mollikey.core.model.Kind
import dev.mollikey.core.model.ObjectRef
import dev.mollikey.core.model.StateLifetime
import dev.mollikey.core.model.StyleProperties
import dev.mollikey.core.model.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One keyboard (D43, D45, D46): use it, its groups, and a box to try it with the real MolliKey. A built-in one is
 * changed in place, with Restore original (D57); a pack's is read-only until copied. Rename, copy, export and delete
 * are in the ⋮ menu; language, theme, feedback, timing and states under "More settings".
 */
@Composable
internal fun KeyboardScreen(a: Authoring, ws: Workspace, keyboardId: String, go: (Route) -> Unit, replace: (Route) -> Unit, back: () -> Unit) {
    val k = ws.keyboards.firstOrNull { it.id == keyboardId } ?: run { Text("This keyboard no longer exists.", Modifier.padding(16.dp)); return }
    // Only a pack's keyboard is read-only (D57: built-ins are edited in place). Built-ins aren't deleted (Restore needs them).
    val readOnly = keyboardId in a.readOnly.keyboards
    val deletable = keyboardId !in a.builtIn.keyboards
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var renaming by remember(keyboardId) { mutableStateOf(false) }
    var copying by remember(keyboardId) { mutableStateOf(false) }
    var deleting by remember(keyboardId) { mutableStateOf(false) }
    var adding by remember(keyboardId) { mutableStateOf(false) }
    val popupOnly by produceState(emptySet<String>(), ws) { value = withContext(Dispatchers.Default) { a.config.popupOnlyGroups() } }
    val popupGroups by produceState(emptyList<String>(), ws, keyboardId, popupOnly) {
        value = withContext(Dispatchers.Default) {
            popupOnly.filter { keyboardId in a.config.keyboardsUsing(ObjectRef(Kind.GROUP, it)) }.sortedBy { groupTitle(ws, it) }
        }
    }
    val unreachable = remember(ws, keyboardId) { Wayfinding.unreachableGroups(ws, keyboardId).toSet() }
    val effective by effectiveKeyboard(a)
    val inUse = effective == keyboardId
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            a.say(withContext(Dispatchers.IO) {
                when (val r = a.config.exportKeyboardArchive(keyboardId)) {
                    is ArchiveExport.Unavailable -> "Not exported: ${r.message}"
                    is ArchiveExport.Exported -> runCatching {
                        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(r.bytes) } ?: error("no stream")
                        ("Exported. " + r.notes.joinToString(" ")).trim()
                    }.getOrElse { "Could not write the file." }
                }
            })
        }
    }
    /** Adding a group that needs states (Shift, for example) declares them. */
    fun addGroup(g: String) = a.perform("Added ${groupTitle(ws, g)}.") {
        a.config.addGroupToKeyboard(keyboardId, g).let { r -> if (r is EditResult.Unavailable && "Declare" in r.message) a.config.addGroupToKeyboard(keyboardId, g, true) else r }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        ScreenHeader(k.name ?: k.id, null, onBack = null) {
            var menu by remember { mutableStateOf(false) }
            Box {
                IconAction(Icons.Filled.MoreVert, "Keyboard options") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (!readOnly) DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; renaming = true })
                    DropdownMenuItem(text = { Text("Copy") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = { menu = false; copying = true })
                    DropdownMenuItem(text = { Text("Export") }, leadingIcon = { Icon(Icons.Filled.Share, null) }, onClick = { menu = false; exporter.launch("$keyboardId.mollikey") })
                    if (deletable) DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; deleting = true })
                }
            }
        }
        if (readOnly) ReadOnlyBanner("keyboard", packOf(ws, Kind.KEYBOARD, keyboardId)) { copying = true }
        else RestoreOriginal(a, Kind.KEYBOARD, keyboardId, "keyboard")
        // "You type with this" only when it is true: MolliKey on and chosen in Android, and this keyboard chosen in it.
        val ime = rememberImeStatus()
        if (!inUse) Button(modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).semantics { contentDescription = "Use this keyboard" }, onClick = {
            a.repo.selectedKeyboardId = keyboardId
            a.say(if (ime.ready) "You now type with “${k.name ?: k.id}”." else "Chosen. Turn MolliKey on to type with it.")
        }) { Icon(Icons.Filled.Keyboard, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Use") }
        else Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = if (ime.ready) "You type with this keyboard" else "Chosen as MolliKey's keyboard" }) {
            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("In use", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        }
        if (inUse && !ime.ready) ImeSetupPrompt(ime)

        SectionTitle("Groups", "A keyboard is made of groups (grids of keys). The one with the house opens first; keys open the others.")
        k.groupIds.forEachIndexed { i, g ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    NavRow(groupTitle(ws, g), ws.groups.firstOrNull { it.id == g }?.let { plural(it.placements.size, "key") } ?: "language version", leading = {
                        if (i == 0) Icon(Icons.Filled.Home, contentDescription = "Opens first", tint = MaterialTheme.colorScheme.primary)
                        else Spacer(Modifier.width(24.dp))
                    }) { go(Route.Group(g, keyboardId)) }
                }
                var menu by remember(g) { mutableStateOf(false) }
                if (!readOnly && k.groupIds.size > 1) Box {
                    IconAction(Icons.Filled.MoreVert, "Options for ${groupTitle(ws, g)}") { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (i != 0) DropdownMenuItem(text = { Text("Open first") }, leadingIcon = { Icon(Icons.Filled.Home, null) },
                            onClick = { menu = false; a.perform("Opens in ${groupTitle(ws, g)}.") { a.config.setInitialGroup(keyboardId, g) } })
                        DropdownMenuItem(text = { Text("Remove") }, leadingIcon = { Icon(Icons.Filled.RemoveCircleOutline, null) }, onClick = {
                            menu = false
                            val newStart = if (i == 0) k.groupIds[1] else null
                            a.perform("Removed ${groupTitle(ws, g)} (it is kept in Library › Groups).") { a.config.removeGroupFromKeyboard(keyboardId, g, newStart) }
                        })
                    }
                }
            }
            // A dead end, said where it is, with the fix one tap away (D46).
            if (!readOnly && g in unreachable) Row(Modifier.padding(start = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Unreachable", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { contentDescription = "No key opens ${groupTitle(ws, g)}, so it can't be reached" })
                Info("No key opens “${groupTitle(ws, g)}”, so it can't be reached. Fix adds a key that opens it and a key there to come back.", "Unreachable")
                IconTextAction(Icons.Filled.AddLink, "Fix", "Add keys to go there and back") {
                    a.perform("Added a key to open ${groupTitle(ws, g)} and a key to come back.") { a.config.edit { w -> Wayfinding.addWayThereAndBack(w, keyboardId, g) } }
                }
            }
        }
        if (!readOnly) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            NewItemRow("New group") { go(Route.NewGroup(forKeyboard = keyboardId)) }
            CompactIconTextButton(Icons.AutoMirrored.Filled.LibraryBooks, "Existing", "Add a group you have") { adding = true }
        }
        // The bar above the keys (D50): an ordinary group, edited like any other; shown when there is nothing to suggest.
        SectionTitle("Dynamic bar", "The bar above the keys shows what fits what you're doing: suggestions while you type, what you just copied, " +
            "otherwise these tools. The tools are keys: open them to add, remove or rearrange.")
        val toolbar = k.toolbarGroupId?.let { t -> ws.groups.firstOrNull { it.id == t } }
        if (toolbar != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { NavRow(groupTitle(ws, toolbar.id), plural(toolbar.placements.size, "tool")) { go(Route.Group(toolbar.id, keyboardId)) } }
            if (!readOnly) IconAction(Icons.Filled.RemoveCircleOutline, "Remove the tools") {
                a.perform("Removed the bar's tools (they are kept in Library \u203A Groups).") {
                    a.config.edit { w -> w.copy(keyboards = w.keyboards.map { if (it.id == keyboardId) it.copy(toolbarGroupId = null) else it }) }
                }
            }
        } else if (!readOnly) CompactIconTextButton(Icons.Filled.Add, "Tools", "Add tools to the bar") {
            a.perform("Added tools to the bar. Open them to change them.") { a.config.edit { w -> dev.mollikey.core.edit.CreationFlows.newToolbar(w, keyboardId).first } }
        }
        if (!readOnly) SwitchSetting("Steady bar", k.barSteady, own = k.barSteady,
            onChange = { on -> a.perform(if (on) "Steady bar on." else "Dynamic bar on.") { a.config.setKeyboardBarSteady(keyboardId, on) } },
            onDefault = { a.perform("Dynamic bar on.") { a.config.setKeyboardBarSteady(keyboardId, false) } })
        if (adding) AlertDialog(onDismissRequest = { adding = false }, confirmButton = {}, title = { Text("Add a group you have") },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } },
            text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                MineThenBuiltIn(ws.groups.filter { it.id !in k.groupIds && it.id !in popupOnly }, { it.id in a.builtIn.groups }, emptyMine = "None yet") { g ->
                    NavRow(groupTitle(ws, g.id), plural(g.placements.size, "key")) { adding = false; addGroup(g.id) }
                }
            } })
        if (renaming) NameDialog("Rename keyboard", k.name ?: "", onDismiss = { renaming = false }) { n -> renaming = false; a.perform("Renamed.") { a.config.renameKeyboard(keyboardId, n) } }
        if (copying) NameDialog("Name your copy", "My ${k.name ?: k.id}", onDismiss = { copying = false }) { n ->
            copying = false
            a.create("Made your copy “$n”. It is yours to change.", { w -> Copying.copyKeyboard(w, keyboardId, n) }) { id -> replace(Route.Keyboard(id)) }
        }
        if (deleting) {
            // What would go with it, named (reference-based: only what nothing else refers to); keeping it is one tap.
            val unused = remember(ws, keyboardId) { Deleting.unusedAfterDeleting(ws, keyboardId, a.builtIn.all) }
            val groups = unused.filter { it.kind == dev.mollikey.core.model.Kind.GROUP }.mapNotNull { r -> ws.groups.firstOrNull { it.id == r.id }?.let { readable(it.name, it.id) } }
            val keys = unused.count { it.kind == dev.mollikey.core.model.Kind.BUTTON }
            var alsoUnused by remember { mutableStateOf(true) }
            AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete “${k.name ?: k.id}”?") },
                icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (groups.isNotEmpty() || keys > 0) Row(verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(alsoUnused, role = androidx.compose.ui.semantics.Role.Checkbox) { alsoUnused = it }) {
                        Checkbox(alsoUnused, null)
                        Text("Also " + listOfNotNull(groups.takeIf { it.isNotEmpty() }?.let { plural(it.size, "group") + " (" + it.joinToString() + ")" },
                            keys.takeIf { it > 0 }?.let { plural(it, "key") }).joinToString(", "), modifier = Modifier.weight(1f))
                        Info("Nothing else uses them. Untick to keep them in the Library. You can undo either way.", "Also delete")
                    }
                } },
                confirmButton = { TextButton(onClick = {
                    deleting = false
                    if (a.repo.selectedKeyboardId == keyboardId) a.repo.selectedKeyboardId = null
                    val all = alsoUnused
                    a.perform("Deleted “${k.name ?: k.id}”.", then = { back() }) {
                        a.config.edit { w -> Deleting.deleteKeyboard(w, keyboardId, alsoUnused = all, builtIn = a.builtIn.all) }
                    }
                }) { Text("Delete") } },
                dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
        }

        if (inUse && ime.ready) {
            SectionTitle("Try it")
            var text by remember { mutableStateOf("") }
            OutlinedTextField(text, { text = it }, label = { Text("Type here") }, leadingIcon = { Icon(Icons.Filled.Keyboard, null) }, modifier = Modifier.fillMaxWidth())
        }

        if (!readOnly) MoreSettings("More settings") {
            if (popupGroups.isNotEmpty()) {
                SectionTitle("Popup groups")
                popupGroups.forEach { id -> NavRow(groupTitle(ws, id)) { go(Route.Group(id, keyboardId)) } }
            }
            KeyboardMoreSettings(a, ws, k)
        }
        Spacer(Modifier.height(8.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyboardMoreSettings(a: Authoring, ws: Workspace, k: Keyboard) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val keyboardId = k.id
    val config = a.config
    var lastResult by remember(keyboardId) { mutableStateOf<String?>(null) }
    val usage by produceState<Map<ObjectRef, List<String>>?>(null, ws) { value = withContext(Dispatchers.Default) { config.keyboardUsage() } }
    fun usedBy(kind: Kind, id: String): String = usage?.let { u -> "used by ${plural(u[ObjectRef(kind, id)].orEmpty().size, "keyboard")}" } ?: "counting uses…"

    // Language (D39): a shared profile; editing it never touches this keyboard's keys or layout.
    val langUsages by produceState<Map<String, LanguageUsage>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { config.languageUsages() } }
    var editingLanguage by remember(keyboardId) { mutableStateOf<String?>(null) }
    LanguageReference(ws, k.languageProfileId, k.languageProfileId?.let { langUsages[it] },
        onChoose = { id -> a.perform("Language set.") { config.setLanguageProfile(keyboardId, id) } },
        onEditShared = { lastResult = null; editingLanguage = it },
        onDetach = { a.perform("This keyboard now has its own copy of the language.") { config.detachLanguage(keyboardId) } },
        onCreateAndUse = { n, tag -> a.perform("Created and chose $n.") {
            when (val c = config.createLanguageProfile(n, tag)) { is EditResult.Applied -> config.setLanguageProfile(keyboardId, c.createdId); else -> c } } }, isReadOnly = { id -> a.readOnly.has(dev.mollikey.core.model.Kind.LANGUAGE_PROFILE, id) })
    editingLanguage?.let { pid ->
        LanguageProfileDialog(ws, pid, langUsages[pid], a.message, onDismiss = { editingLanguage = null; lastResult = null },
            onRename = { n -> a.perform("Renamed.") { config.renameLanguageProfile(pid, n) } },
            onTag = { t -> a.perform("Language tag set.") { config.setLanguageTag(pid, t) } },
            onWritingSystems = { ids -> a.perform("Writing systems set.") { config.setWritingSystems(pid, ids) } },
            onInputMethod = { m -> a.perform("Input method set.") { config.setInputMethod(pid, m) } },
            onRules = { r -> a.perform("Rules saved.") { config.setLanguageRules(pid, r) } },
            onNewWritingSystem = { n, script, dir -> a.perform("Created writing system $n.") {
                when (val c = config.createWritingSystem(n, script, dir)) {
                    is EditResult.Applied -> config.setWritingSystems(pid, (ws.languageProfiles.firstOrNull { it.id == pid }?.writingSystemIds ?: emptyList()) + c.createdId!!)
                    else -> c
                } } },
            onDirection = { wid, d -> a.perform("Text direction set.") { config.setWritingSystemDirection(wid, d) } })
    }

    ReferenceChoice("Theme", k.themeId, ws.themes.map { it.id to (it.name ?: it.id) }, { usedBy(Kind.THEME, it) }) { id -> a.perform("Theme set.") { config.setTheme(keyboardId, id) } }
    var editingTheme by remember(keyboardId) { mutableStateOf(false) }
    var namingTheme by remember(keyboardId) { mutableStateOf(false) }
    var editingThemeProfile by remember(keyboardId) { mutableStateOf<String?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (k.themeId != null) {
            CompactIconTextButton(Icons.Filled.Edit, "Edit", "Edit theme") { editingTheme = true }
            CompactIconTextButton(Icons.Filled.ContentCopy, "Own copy", "Copy the theme for this keyboard") {
                val from = k.themeId ?: return@CompactIconTextButton
                a.perform("This keyboard now has its own copy of the theme.") { when (val c = config.copyTheme(from)) { is EditResult.Applied -> config.setTheme(keyboardId, c.createdId); else -> c } }
            }
        }
        CompactIconTextButton(Icons.Filled.Add, "New", "New theme") { namingTheme = true }
    }
    if (namingTheme) NameDialog("New theme", onDismiss = { namingTheme = false }) { n ->
        namingTheme = false; a.perform("Created and chose $n.") { when (val c = config.createTheme(n)) { is EditResult.Applied -> config.setTheme(keyboardId, c.createdId); else -> c } }
    }
    val themeId = k.themeId
    if (editingTheme && themeId != null) {
        val usages by produceState<Map<String, StyleUsage>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { config.styleUsages() } }
        ThemeDialog(ws, themeId, usedBy(Kind.THEME, themeId).replaceFirstChar { it.uppercase() }, { usages[it] }, onDismiss = { editingTheme = false },
            onRename = { n -> a.perform("Theme renamed.") { config.renameTheme(themeId, n) } },
            onSlot = { slot, pid -> a.perform("Theme style chosen.") { config.setThemeStyle(themeId, slot, pid) } },
            onEditShared = { editingThemeProfile = it },
            onDetach = { slot -> a.perform("The theme now has its own copy of that style.") { config.detachStyle(StyleUser.OfTheme(themeId, slot)) } })
    }
    editingThemeProfile?.let { pid ->
        val u by produceState<StyleUsage?>(null, ws, pid) { value = withContext(Dispatchers.Default) { config.styleUsage(pid) } }
        StyleProfileDialog(ws, pid, u, onDismiss = { editingThemeProfile = null },
            onRename = { n -> a.perform("Style renamed.") { config.renameStyleProfile(pid, n) } },
            onSave = { look, props -> a.perform("Shared style saved.") { config.setStyleProfileLook(pid, look, props) } })
    }
    var fullStyleOverride by remember(keyboardId) { mutableStateOf(false) }
    val ko = k.styleOverride ?: StyleProperties()
    MoreSettings("Style overrides") {
        ColorRow("Key colour", ko.background, null, setHere = "set for this keyboard", unset = "from the theme") { c ->
            a.perform("Key colour saved.") { config.setKeyboardStyleOverride(keyboardId, ko.copy(background = c)) } }
        ColorRow("Text colour", ko.foreground, null, setHere = "set for this keyboard", unset = "from the theme") { c ->
            a.perform("Text colour saved.") { config.setKeyboardStyleOverride(keyboardId, ko.copy(foreground = c)) } }
        CompactIconTextButton(Icons.Filled.Tune, "Full style override…", "Text size, weight, corner radius, border, padding") { fullStyleOverride = true }
    }
    if (fullStyleOverride) {
        StyleOverrideDialog("Keyboard style overrides", k.styleOverride,
            unset = "from the theme", setHere = "set for this keyboard",
            onDismiss = { fullStyleOverride = false },
            onReset = { a.perform("Keyboard style overrides cleared.") { config.setKeyboardStyleOverride(keyboardId, null) } },
            onSave = { props ->
                fullStyleOverride = false
                a.perform("Keyboard style overrides saved.") { config.setKeyboardStyleOverride(keyboardId, props.takeIf { it != StyleProperties() }) }
            })
    }

    val fbUsages by produceState<Map<String, FeedbackUsage>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { config.feedbackUsages() } }
    var editingFeedback by remember(keyboardId) { mutableStateOf<String?>(null) }
    FeedbackReference("Feedback", ws, k.feedbackProfileId, k.feedbackProfileId?.let { fbUsages[it] },
        noneLabel = "Default",
        onChoose = { pid -> a.perform("Feedback set.") { config.setFeedbackProfileFor(FeedbackUser.OfKeyboard(keyboardId), pid) } },
        onEditShared = { editingFeedback = it },
        onDetach = { a.perform("This keyboard now has its own copy of the feedback.") { config.detachFeedback(FeedbackUser.OfKeyboard(keyboardId)) } },
        onCreateAndUse = { n -> a.perform("Created and chose $n.") {
            when (val c = config.createFeedbackProfile(n)) { is EditResult.Applied -> config.setFeedbackProfileFor(FeedbackUser.OfKeyboard(keyboardId), c.createdId); else -> c } } }, isReadOnly = { id -> a.readOnly.has(dev.mollikey.core.model.Kind.FEEDBACK_PROFILE, id) })
    editingFeedback?.let { pid ->
        ws.feedbackProfiles.firstOrNull { it.id == pid }?.let { p ->
            FeedbackSettingsDialog("Shared feedback “${p.name ?: p.id}”", ws, p, describeFeedbackUsage(fbUsages[pid]) + ". Saving changes it everywhere it is used.",
                "Save", onDismiss = { editingFeedback = null },
                onSave = { f -> editingFeedback = null; a.perform("Shared feedback saved.") { config.setFeedbackProfileSettings(pid, f) } },
                onRename = { n -> a.perform("Renamed.") { config.renameFeedbackProfile(pid, n) } })
        }
    }

    // D62: the app's key height, unless this keyboard sets its own (one line, D47).
    val appHeight = ws.app.keyHeightDp ?: dev.mollikey.core.resolve.KeyHeightResolver.DEFAULT_DP
    Cascaded("Key height", "${(k.keyHeightDp ?: appHeight).toInt()} dp", if (ws.app.keyHeightDp != null) "the app" else "the defaults",
        "this keyboard", "the app", setHere = k.keyHeightDp != null,
        onUseParent = { a.perform("Key height follows the app again.") { config.setKeyboardKeyHeight(keyboardId, null) } }) {
        HeightSetting(k.keyHeightDp, appHeight, "For this keyboard", onSet = { h -> a.perform("Key height ${h.toInt()} dp for this keyboard.") { config.setKeyboardKeyHeight(keyboardId, h) } }, onDefault = null)
    }

    SectionTitle("Timing")
    var kbTiming by remember(keyboardId) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(k.interaction?.let { t -> listOfNotNull(t.longPressMs?.let { "long press $it ms" }, t.doubleTapMs?.let { "double tap $it ms" },
            t.repeatInitialDelayMs?.let { "repeat $it ms" }).joinToString(", ").ifEmpty { "custom" } } ?: "Default", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        IconAction(Icons.Filled.Edit, "Timing") { kbTiming = true }
    }
    if (kbTiming) TimingDialog("Timing for this keyboard", k.interaction, "the defaults", onDismiss = { kbTiming = false }) { t ->
        kbTiming = false; a.perform("Timing saved.") { config.setInteractionTiming(TimingTarget.OfKeyboard(keyboardId), t) }
    }

    // States (Shift, Caps lock, a mode of your own): what keys can depend on. Generic: no Shift type.
    SectionTitle("States", "Modes keys can depend on, such as Shift or Caps lock. A one-press state goes back after one key; a lasting one stays until changed.")
    k.stateIds.mapNotNull { id -> ws.states.firstOrNull { it.id == id } }.forEach { def ->
        var editingState by remember(def.id) { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${def.id}  ${def.values.joinToString("/")}" + if (def.lifetime == StateLifetime.STICKY) "" else "  \u2460",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).semantics {
                    contentDescription = "${def.id}: ${def.values.joinToString(" or ")}, " + if (def.lifetime == StateLifetime.STICKY) "stays until changed" else "one keypress" })
            IconAction(Icons.Filled.Edit, "Edit ${def.id}") { editingState = true }
            IconAction(Icons.Filled.RemoveCircleOutline, "Remove ${def.id}") { a.perform("Removed state ${def.id}.") { config.removeStateFromKeyboard(keyboardId, def.id) } }
        }
        if (editingState) StateDialog(def, onDismiss = { editingState = false }) { initial, lifetime, reset, newValue ->
            editingState = false
            a.perform("State ${def.id} updated.") {
                // One command per change; the first refusal stops the rest.
                var r: EditResult? = null
                newValue?.let { v -> r = config.addStateValue(def.id, v); if (r !is EditResult.Applied) return@perform r }
                if (initial != def.initial) { r = config.setStateInitial(def.id, initial); if (r !is EditResult.Applied) return@perform r }
                if (lifetime != def.lifetime || reset != def.resetValue) r = config.setStateLifetime(def.id, lifetime, reset)
                r ?: EditResult.Unavailable("Nothing changed")
            }
        }
    }
    var definingState by remember(keyboardId) { mutableStateOf(false) }
    var addingState by remember(keyboardId) { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CompactIconTextButton(Icons.Filled.Add, "New", "New state") { definingState = true }
        if (ws.states.any { it.id !in k.stateIds }) Box {
            CompactIconTextButton(Icons.AutoMirrored.Filled.LibraryBooks, "Existing", "Use an existing state") { addingState = true }
            DropdownMenu(expanded = addingState, onDismissRequest = { addingState = false }) {
                ws.states.filter { it.id !in k.stateIds }.forEach { st ->
                    DropdownMenuItem(text = { Text(st.id) }, onClick = { addingState = false; a.perform("Added ${st.id}.") { config.addStateToKeyboard(keyboardId, st.id) } })
                }
            }
        }
    }
    if (definingState) NewStateDialog(onDismiss = { definingState = false }) { id, values, initial, lifetime ->
        definingState = false
        a.perform("Defined $id for this keyboard.") {
            when (val c = config.createState(id, values, initial, lifetime, null)) { is EditResult.Applied -> config.addStateToKeyboard(keyboardId, id); else -> c }
        }
    }
    }
}
