package dev.mollikey.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.mollikey.core.bridge.WordStore
import dev.mollikey.core.config.ConfigurationService
import dev.mollikey.core.config.PackResult
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.model.TextSanitizer
import dev.mollikey.core.model.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * D49: the word engine's words, per language: your own (added or imported from a text file), how many came with
 * packs, and, only if you turn it on, what was learned from your typing (erasable).
 */
@Composable
internal fun WordsScreen(a: Authoring, ws: Workspace) {
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    // Languages your keyboards use, plus any that already have words.
    var loaded by remember { mutableStateOf(false) }
    val summaryResult by produceState<Pair<Map<String, WordStore.Counts>, String?>>(emptyMap<String, WordStore.Counts>() to null, version) {
        value = withContext(Dispatchers.IO) {
            runCatching { a.repo.words.summary() to null }
                .getOrElse { emptyMap<String, WordStore.Counts>() to "Could not read saved words." }
        }
        loaded = true
    }
    val summary = summaryResult.first
    val summaryError = summaryResult.second
    val languages = (ws.languageProfiles.mapNotNull { runCatching { WordStore.key(it.language) }.getOrNull() } + summary.keys).distinct().sorted()
    var open by remember { mutableStateOf<String?>(null) }
    var learning by remember { mutableStateOf(a.repo.learnWords) }
    var confirmErase by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenHeader("Words", "The words MolliKey completes and corrects, per language: yours first, then those from packs. Everything stays on this phone.", onBack = null)
        if (summaryError != null) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    Text(summaryError, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { version++ }, modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) { Text("Try again") }
                }
            }
        }
        if (loaded && summaryError == null && languages.isEmpty()) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Text("No languages with word lists yet. Add a language in Library or install a pack.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
            }
        }
        languages.forEach { l ->
            val c = summary[l] ?: WordStore.Counts(0, 0, 0)
            NavRow(languageName(ws, l), listOfNotNull("${c.mine} yours", c.packs.takeIf { it > 0 }?.let { "$it from packs" }, c.learned.takeIf { it > 0 }?.let { "$it learned" }).joinToString(" · ")) {
                open = if (open == l) null else l
            }
            if (open == l) YourWords(a, l) { version++ }
        }

        SectionTitle("Learning", "When on, MolliKey counts the words you type (and which word follows which) to suggest them. Only on this phone; never in password or private fields; erase it any time.")
        Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Psychology, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text("Learn from my typing", Modifier.weight(1f).padding(start = 16.dp))
            Switch(learning, { on -> learning = on; a.repo.learnWords = on; if (!on) scope.launch(Dispatchers.IO) { a.repo.words.flush() } },
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = "Learn from my typing" })
        }
        if ((summary.values.sumOf { it.learned }) > 0)
            CompactIconTextButton(Icons.Filled.DeleteSweep, "Erase", "Erase what was learned") { confirmErase = true }
    }
    if (confirmErase) AlertDialog(onDismissRequest = { confirmErase = false },
        icon = { Icon(Icons.Filled.DeleteSweep, contentDescription = null) },
        title = { Text("Erase what was learned?") },
        confirmButton = { TextButton(onClick = { confirmErase = false; scope.launch(Dispatchers.IO) { a.repo.words.eraseLearned(); withContext(Dispatchers.Main) { version++; a.say("Erased what was learned.") } } }) { Text("Erase") } },
        dismissButton = { TextButton(onClick = { confirmErase = false }) { Text("Cancel") } })
}

@Composable
private fun YourWords(a: Authoring, language: String, changed: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var wordsLoaded by remember { mutableStateOf(false) }
    val wordsResult by produceState<Pair<List<String>, String?>>(emptyList<String>() to null, version) {
        value = withContext(Dispatchers.IO) {
            runCatching { a.repo.words.mine(language) to null }
                .getOrElse { emptyList<String>() to "Could not read your word list." }
        }
        wordsLoaded = true
    }
    val words = wordsResult.first
    val wordsError = wordsResult.second
    var adding by remember { mutableStateOf("") }
    fun add(text: String) = scope.launch {
        val n = withContext(Dispatchers.IO) { runCatching { a.repo.words.addMine(language, text) }.getOrNull() }
        if (n == null) a.say("Could not save those words.", failure = true)
        else {
            a.say(if (n == 0) "Nothing new to add." else "Added $n word${if (n == 1) "" else "s"}.")
            adding = ""; version++; changed()
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(8 * 1024 * 1024).toString(Charsets.UTF_8) } }.getOrNull() }
            if (text == null) a.say("Could not read that file.", failure = true) else add(text)
        }
    }
    Column(Modifier.padding(start = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(adding, { adding = it }, label = { Text("Word") }, singleLine = true, modifier = Modifier.weight(1f))
            IconAction(Icons.Filled.Add, "Add the word", enabled = adding.isNotBlank()) { add(adding) }
            IconAction(Icons.Filled.FileOpen, "Import words from a text file") { importer.launch(arrayOf("text/plain", "text/*", "application/octet-stream")) }
            Info("A text file with one word per line (or separated by spaces or commas). Earlier words are suggested first.", "Import")
        }
        if (wordsError != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(wordsError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { version++ }, modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) { Text("Try again") }
            }
        } else if (wordsLoaded && words.isEmpty()) {
            Text("No personal words yet. Type a word above or import a text file.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            words.take(200).forEach { w ->
                InputChip(selected = false, onClick = {}, label = { Text(w) }, modifier = Modifier.heightIn(min = 48.dp), trailingIcon = {
                    IconAction(Icons.Filled.Close, "Remove $w") { scope.launch { withContext(Dispatchers.IO) { a.repo.words.removeMine(language, w) }; version++; changed() } }
                })
            }
        }
        if (words.size > 200) Text("and ${words.size - 200} more", style = MaterialTheme.typography.bodySmall)
    }
}

private fun languageName(ws: Workspace, key: String) =
    ws.languageProfiles.firstOrNull { runCatching { WordStore.key(it.language) }.getOrNull() == key }?.let { (it.name ?: it.id).substringBefore(" (") } ?: key

/**
 * D55: installed packs: what each is, its version, licence and who made it; remove one (what your own things use
 * stays). A pack is a file: open it here, from Import, from your browser's downloads ("Open with MolliKey"), or share
 * it to MolliKey. Get packs (D58) opens the pack site in the browser: MolliKey itself has no internet access.
 */
@Composable
internal fun PacksScreen(a: Authoring, ws: Workspace) {
    var removing by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenHeader("Packs", "Languages, keyboards and word lists in one file, made by others or by you. MolliKey never goes online: Get packs opens your browser; open the file you download with MolliKey.", onBack = null)
        a.repo.dictionaryProblem?.let { problem ->
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    Text(problem, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = a.repo::reloadPinyin, modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) { Text("Reload dictionaries") }
                }
            }
        }
        if (ws.packs.isEmpty()) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Text("None yet. Open a .mollikey pack file or browse packs online.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
            }
        }
        ws.packs.forEach { p ->
            val safeName = TextSanitizer.stripControlAndBidi(p.name).ifBlank { p.id }
            val safeLicence = TextSanitizer.stripControlAndBidi(p.licence)
            val safeDescription = p.description?.let(TextSanitizer::stripControlAndBidi)?.takeIf { it.isNotBlank() }
            val safeAttribution = p.attribution?.let(TextSanitizer::stripControlAndBidi)?.takeIf { it.isNotBlank() }
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Inventory2, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(safeName, style = MaterialTheme.typography.bodyLarge)
                    Text("v${p.version} · $safeLicence", style = MaterialTheme.typography.bodySmall)
                }
                Info(listOfNotNull(safeDescription, safeAttribution?.let { "By $it." }, "Licence: $safeLicence.",
                    p.wordLanguages.takeIf { it.isNotEmpty() }?.let { "Words: ${it.joinToString()}." },
                    "Pinyin dictionary.".takeIf { "pinyin" in p.lexicons }).joinToString(" "), safeName)
                IconAction(Icons.Filled.Delete, "Remove $safeName") { removing = p.id }
            }
        }
        Row { GetPacksAction(a); OpenPackRow(a) }
    }
    removing?.let { id ->
        val p = ws.packs.first { it.id == id }
        val safeName = TextSanitizer.stripControlAndBidi(p.name).ifBlank { p.id }
        AlertDialog(onDismissRequest = { removing = null }, icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
            title = { Text("Remove “$safeName”?") },
            text = { Text("Its keyboards and words go. Parts your own keyboards use stay, as yours.") },
            confirmButton = { TextButton(onClick = { removing = null; a.perform("Removed $safeName.") { a.repo.removePack(id) } }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } })
    }
}

/** D58: the pack site, in the person's browser (an ordinary link: MolliKey needs no internet permission for it). */
@Composable
private fun GetPacksAction(a: Authoring) {
    val context = LocalContext.current
    val siteUrl = androidx.compose.ui.res.stringResource(dev.mollikey.app.R.string.pack_site)
    CompactIconTextButton(Icons.Filled.OpenInBrowser, "Get packs", "Get packs in your browser") {
        val site = siteUrl.toUri()
        val open = android.content.Intent(android.content.Intent.ACTION_VIEW, site).addCategory(android.content.Intent.CATEGORY_BROWSABLE)
        try { context.startActivity(open) } catch (e: android.content.ActivityNotFoundException) { a.say("No browser to open ${site.host}. Get the pack file another way, then open it here.") }
    }
}

@Composable
private fun OpenPackRow(a: Authoring) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { readPackLimited(context, uri, PackArchive.MAX_BYTES.toInt()) }
            if (bytes == null) a.say("Could not open: the file is not a MolliKey pack, unreadable, or too large.", failure = true) else offerPack(a, bytes)
        }
    }
    CompactIconTextButton(Icons.Filled.FileOpen, "Open a pack", "Open a pack file") { picker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-mollikey-pack")) }
}

/**
 * Peeks the first 4 bytes on a single [InputStream] without `mark`/`reset` (ContentResolver streams do not support
 * marking), enforcing [zipLimit] for `PK` ZIPs and [nonZipLimit] (or immediate refusal when null) otherwise.
 */
internal fun readStreamWithHeader(
    input: java.io.InputStream,
    zipLimit: Int,
    nonZipLimit: Int?,
): ByteArray? {
    val head = ByteArray(4)
    var headLen = 0
    while (headLen < 4) {
        val n = input.read(head, headLen, 4 - headLen)
        if (n < 0) break
        headLen += n
    }
    if (headLen == 0) return if (nonZipLimit == null) null else ByteArray(0)
    val isPk = headLen >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
    val limit = if (isPk) zipLimit else (nonZipLimit ?: return null)
    if (headLen > limit) return null
    val out = java.io.ByteArrayOutputStream()
    out.write(head, 0, headLen)
    val buf = ByteArray(8192)
    while (out.size() <= limit) {
        val n = input.read(buf, 0, minOf(buf.size, limit + 1 - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return if (out.size() <= limit) out.toByteArray() else null
}

internal fun readPackLimited(context: android.content.Context, uri: android.net.Uri, limit: Int = PackArchive.MAX_BYTES.toInt()): ByteArray? =
    runCatching { context.contentResolver.openInputStream(uri)?.use { input -> readStreamWithHeader(input, limit, nonZipLimit = null) } }.getOrNull()

internal fun readImportLimited(
    context: android.content.Context,
    uri: android.net.Uri,
    zipLimit: Int = PackArchive.MAX_BYTES.toInt(),
    nonZipLimit: Int = ConfigurationService.MAX_CONFIG_BYTES,
): ByteArray? =
    runCatching { context.contentResolver.openInputStream(uri)?.use { input -> readStreamWithHeader(input, zipLimit, nonZipLimit) } }.getOrNull()

/**
 * Read a pack and show it before anything is installed (D55; the UX review found Open and Import installed at once):
 * every route — opened with MolliKey, shared to it, Open a pack, Import — goes through the same offer, and only its
 * Install button installs. A file that isn't a usable pack is refused with its reasons; nothing changes.
 */
internal suspend fun offerPack(a: Authoring, bytes: ByteArray) {
    when (val r = withContext(Dispatchers.Default) { PackArchive.read(bytes) }) {
        is PackArchive.Read.Ok -> a.packOffer = bytes to r.pack
        is PackArchive.Read.Refused -> a.say("Not a pack MolliKey can use: " + r.problems.take(3).joinToString("; "))
    }
}

/** Install a pack file and say what happened, plainly. */
internal suspend fun installPack(a: Authoring, bytes: ByteArray) {
    when (val r = a.saveDraft({ a.repo.installPack(bytes) }) { (it as? PackResult.Installed)?.state }) {
        is PackResult.Installed -> {
            val safeName = TextSanitizer.stripControlAndBidi(r.pack.name).ifBlank { r.pack.id }
            val safeLicence = TextSanitizer.stripControlAndBidi(r.pack.licence)
            a.say("Installed $safeName (v${r.pack.version}, $safeLicence)." + r.notes.joinToString("") { " $it" })
        }
        is PackResult.Rejected -> a.say("Not installed: " + (r.problems + (r.report?.errors?.take(3)?.map { it.message } ?: emptyList())).joinToString("; "))
        is PackResult.Unavailable -> a.say("Not installed. ${r.message}", failure = true)
    }
}
