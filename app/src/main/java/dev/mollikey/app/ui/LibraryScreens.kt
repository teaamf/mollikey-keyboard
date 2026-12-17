package dev.mollikey.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.SmartButton
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mollikey.core.edit.FeedbackUsage
import dev.mollikey.core.edit.LanguageUsage
import dev.mollikey.core.edit.StyleUsage
import dev.mollikey.core.edit.StyleUser
import dev.mollikey.core.model.Kind
import dev.mollikey.core.model.ObjectRef
import dev.mollikey.core.model.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Library (D43): the shared things keys, groups and keyboards use, kept apart from the Build hierarchy. Each list shows
 * where an item is used, opens the existing editor for it, and offers "New".
 */
@Composable
internal fun LibraryHome(ws: Workspace, go: (Route) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ScreenHeader("Library", "The parts your keyboards are made of. Change one here and it changes everywhere it is used.", onBack = null)
        NavRow("Keys", "${ws.buttons.size}", leading = { Icon(Icons.Filled.SmartButton, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { go(Route.Keys) }
        NavRow("Groups", "${ws.groups.size}", leading = { Icon(Icons.Filled.GridView, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { go(Route.Groups) }
        NavRow("Pictures & sounds", "${ws.assets.size}", leading = { Icon(Icons.Filled.PermMedia, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { go(Route.Assets) }
        NavRow("Styles & themes", "${ws.styleProfiles.size} styles \u00B7 ${ws.themes.size} themes", leading = { Icon(Icons.Filled.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { go(Route.Styles) }
        NavRow("Feedback", "${ws.feedbackProfiles.size}", leading = { Icon(Icons.Filled.Vibration, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { go(Route.Feedback) }
        NavRow("Languages", "${ws.languageProfiles.size}", leading = { Icon(Icons.Filled.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { go(Route.Languages) }
        NavRow("Phrases", "${ws.payloads.size}", leading = { Icon(Icons.Filled.ChatBubbleOutline, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { go(Route.Phrases) }
        NavRow("Words", null, leading = { Icon(Icons.Filled.Spellcheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { go(Route.Words) }
        NavRow("Packs", "${ws.packs.size}", leading = { Icon(Icons.Filled.Inventory2, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { go(Route.Packs) }
    }
}

/** Built-in examples are read-only (D46): opening one offers your own copy. */
@Composable
private fun CopyBuiltIn(what: String, name: String, onDismiss: () -> Unit, onCopy: () -> Unit) =
    AlertDialog(onDismissRequest = onDismiss, title = { Text("“$name” is built in") },
        text = { Text("Built-in $what are examples. Change your own copy instead.") },
        confirmButton = { TextButton(onClick = onCopy) { Text("Copy") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })

/** A fresh id for a copy of [id] among [taken]. */
private fun copyId(id: String, taken: Collection<String>) =
    (sequenceOf("my-$id") + generateSequence(2) { it + 1 }.map { "my-$id-$it" }).first { it !in taken }

@Composable
internal fun AssetsScreen(a: Authoring, ws: Workspace, back: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenHeader("Pictures & sounds", null, onBack = null)
        AssetsInspector(a.repo, a.config, ws, Modifier.weight(1f), perform = { done, command -> a.perform(done) { command() } }, onMessage = { a.say(it) })
    }
}

@Composable
internal fun StylesScreen(a: Authoring, ws: Workspace, back: () -> Unit) {
    val usages by produceState<Map<String, StyleUsage>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { a.config.styleUsages() } }
    val boards by produceState<Map<ObjectRef, List<String>>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { a.config.keyboardUsage() } }
    var editing by remember { mutableStateOf<String?>(null) }
    var theme by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf<String?>(null) }   // "style" or "theme"
    var copyOffer by remember { mutableStateOf<Pair<Kind, String>?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ScreenHeader("Styles & themes", null, onBack = null)
        SectionTitle("Themes", "The colours of a whole keyboard.")
        ws.themes.forEach { t ->
            // Only a pack's is copied before changing it; a built-in is changed in place (D57).
            val b = a.readOnly.has(Kind.THEME, t.id)
            NavRow(readable(t.name, t.id), "used by ${plural(boards[ObjectRef(Kind.THEME, t.id)].orEmpty().size, "keyboard")}" + if (a.builtIn.has(Kind.THEME, t.id)) " · built in" else "") {
                if (b) copyOffer = Kind.THEME to t.id else theme = t.id
            }
            RestoreOriginal(a, Kind.THEME, t.id, "theme")
        }
        NewItemRow("New theme") { naming = "theme" }
        SectionTitle("Styles", "A look that keys and groups can share.")
        ws.styleProfiles.forEach { p ->
            val b = a.readOnly.has(Kind.STYLE_PROFILE, p.id)
            NavRow(readable(p.name, p.id), describeUsage(usages[p.id]) + if (a.builtIn.has(Kind.STYLE_PROFILE, p.id)) " · built in" else "") { if (b) copyOffer = Kind.STYLE_PROFILE to p.id else editing = p.id }
            RestoreOriginal(a, Kind.STYLE_PROFILE, p.id, "style")
        }
        NewItemRow("New style") { naming = "style" }
    }
    editing?.let { pid ->
        StyleProfileDialog(ws, pid, usages[pid], onDismiss = { editing = null },
            onRename = { n -> a.perform("Renamed.") { a.config.renameStyleProfile(pid, n) } },
            onSave = { look, props -> a.perform("Style saved.") { a.config.setStyleProfileLook(pid, look, props) } })
    }
    theme?.let { tid ->
        ThemeDialog(ws, tid, "Used by ${plural(boards[ObjectRef(Kind.THEME, tid)].orEmpty().size, "keyboard")}", { usages[it] }, onDismiss = { theme = null },
            onRename = { n -> a.perform("Renamed.") { a.config.renameTheme(tid, n) } },
            onSlot = { slot, pid -> a.perform("Theme style chosen.") { a.config.setThemeStyle(tid, slot, pid) } },
            onEditShared = { theme = null; editing = it },
            onDetach = { slot -> a.perform("The theme now has its own copy of that style.") { a.config.detachStyle(StyleUser.OfTheme(tid, slot)) } })
    }
    copyOffer?.let { (kind, id) ->
        val name = if (kind == Kind.THEME) readable(ws.themes.firstOrNull { it.id == id }?.name, id) else readable(ws.styleProfiles.firstOrNull { it.id == id }?.name, id)
        CopyBuiltIn(if (kind == Kind.THEME) "themes" else "styles", name, onDismiss = { copyOffer = null }) {
            copyOffer = null
            if (kind == Kind.THEME) a.perform("Made your copy of “$name”.") { a.config.copyTheme(id) }
            else a.perform("Made your copy of “$name”.") {
                a.config.edit { w -> w.copy(styleProfiles = w.styleProfiles + w.styleProfiles.first { it.id == id }.copy(id = copyId(id, w.styleProfiles.map { it.id }), name = "My $name")) }
            }
        }
    }
    naming?.let { what ->
        NameDialog(if (what == "theme") "New theme" else "New style", onDismiss = { naming = null }) { n ->
            naming = null
            a.perform("Created $n.") { if (what == "theme") a.config.createTheme(n) else a.config.createStyleProfile(n) }
        }
    }
}

@Composable
internal fun FeedbackScreen(a: Authoring, ws: Workspace, back: () -> Unit) {
    val usages by produceState<Map<String, FeedbackUsage>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { a.config.feedbackUsages() } }
    var editing by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    var copyOffer by remember { mutableStateOf<String?>(null) }
    copyOffer?.let { id ->
        val name = readable(ws.feedbackProfiles.firstOrNull { it.id == id }?.name, id)
        CopyBuiltIn("feedback settings", name, onDismiss = { copyOffer = null }) {
            copyOffer = null
            a.perform("Made your copy of “$name”.") {
                a.config.edit { w -> w.copy(feedbackProfiles = w.feedbackProfiles + w.feedbackProfiles.first { it.id == id }.copy(id = copyId(id, w.feedbackProfiles.map { it.id }), name = "My $name")) }
            }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ScreenHeader("Feedback", "How keys respond when pressed: vibration, click sound, speech, highlight", onBack = null)
        ws.feedbackProfiles.forEach { p ->
            val b = a.readOnly.has(Kind.FEEDBACK_PROFILE, p.id)
            NavRow(readable(p.name, p.id), describeFeedbackUsage(usages[p.id]) + if (a.builtIn.has(Kind.FEEDBACK_PROFILE, p.id)) " · built in" else "") { if (b) copyOffer = p.id else editing = p.id }
            RestoreOriginal(a, Kind.FEEDBACK_PROFILE, p.id, "feedback")
        }
        NewItemRow("New feedback") { naming = true }
    }
    editing?.let { pid ->
        ws.feedbackProfiles.firstOrNull { it.id == pid }?.let { p ->
            FeedbackSettingsDialog("Feedback “${p.name ?: p.id}”", ws, p, describeFeedbackUsage(usages[pid]) + ". Saving changes it everywhere it is used.",
                "Save", onDismiss = { editing = null },
                onSave = { f -> editing = null; a.perform("Feedback saved.") { a.config.setFeedbackProfileSettings(pid, f) } },
                onRename = { n -> a.perform("Renamed.") { a.config.renameFeedbackProfile(pid, n) } })
        }
    }
    if (naming) NameDialog("New feedback settings", onDismiss = { naming = false }) { n -> naming = false; a.perform("Created $n.") { a.config.createFeedbackProfile(n) } }
}

@Composable
internal fun LanguagesScreen(a: Authoring, ws: Workspace, back: () -> Unit) {
    val usages by produceState<Map<String, LanguageUsage>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { a.config.languageUsages() } }
    var editing by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var copyOffer by remember { mutableStateOf<String?>(null) }
    copyOffer?.let { id ->
        val name = ws.languageProfiles.firstOrNull { it.id == id }?.let(::languageTitle) ?: id
        CopyBuiltIn("languages", name, onDismiss = { copyOffer = null }) {
            copyOffer = null
            a.perform("Made your copy of “$name”.") {
                a.config.edit { w -> w.copy(languageProfiles = w.languageProfiles + w.languageProfiles.first { it.id == id }.copy(id = copyId(id, w.languageProfiles.map { it.id }), name = "My $name")) }
            }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ScreenHeader("Languages", "What a keyboard types in, and how (letters, Pinyin, Hangul…)", onBack = null)
        ws.languageProfiles.forEach { p ->
            val b = a.readOnly.has(Kind.LANGUAGE_PROFILE, p.id)
            NavRow(languageTitle(p), inputMethodName(p.inputMethod) + " · " + describeLanguageUsage(usages[p.id]) + if (a.builtIn.has(Kind.LANGUAGE_PROFILE, p.id)) " · built in" else "") {
                if (b) copyOffer = p.id else editing = p.id
            }
            RestoreOriginal(a, Kind.LANGUAGE_PROFILE, p.id, "language")
        }
        NewItemRow("New language") { creating = true }
    }
    editing?.let { pid ->
        LanguageProfileDialog(ws, pid, usages[pid], a.message, onDismiss = { editing = null },
            onRename = { n -> a.perform("Renamed.") { a.config.renameLanguageProfile(pid, n) } },
            onTag = { t -> a.perform("Language tag set.") { a.config.setLanguageTag(pid, t) } },
            onWritingSystems = { ids -> a.perform("Writing systems set.") { a.config.setWritingSystems(pid, ids) } },
            onInputMethod = { m -> a.perform("Input method set.") { a.config.setInputMethod(pid, m) } },
            onRules = { r -> a.perform("Rules saved.") { a.config.setLanguageRules(pid, r) } },
            onNewWritingSystem = { n, script, dir -> a.perform("Created writing system $n.") {
                when (val c = a.config.createWritingSystem(n, script, dir)) {
                    is dev.mollikey.core.config.EditResult.Applied -> a.config.setWritingSystems(pid, (ws.languageProfiles.firstOrNull { it.id == pid }?.writingSystemIds ?: emptyList()) + c.createdId!!)
                    else -> c
                } } },
            onDirection = { wid, d -> a.perform("Text direction set.") { a.config.setWritingSystemDirection(wid, d) } })
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        var tag by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { creating = false }, title = { Text("New language") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, placeholder = { Text("Welsh") }, singleLine = true)
                OutlinedTextField(tag, { tag = it }, label = { Text("Code") }, placeholder = { Text("cy") }, singleLine = true)
            } },
            confirmButton = { TextButton(enabled = name.isNotBlank() && tag.isNotBlank(), onClick = {
                creating = false; a.perform("Created $name.") { a.config.createLanguageProfile(name, tag.trim()) }
            }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Cancel") } })
    }
}

@Composable
internal fun PhrasesScreen(a: Authoring, ws: Workspace, back: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ScreenHeader("Phrases", null, onBack = null)
        PhrasesSection(ws, a)
    }
}
