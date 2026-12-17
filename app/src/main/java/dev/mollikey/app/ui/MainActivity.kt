package dev.mollikey.app.ui

import androidx.compose.material.icons.filled.Inventory2
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import java.io.File
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.ui.platform.LocalLifecycleOwner
import dev.mollikey.app.Readiness
import dev.mollikey.core.assets.KeyboardArchive
import dev.mollikey.core.config.ArchiveExport
import dev.mollikey.app.data.Repository
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.ActiveConfiguration
import dev.mollikey.core.config.CheckResult
import dev.mollikey.core.config.ConfigurationService
import dev.mollikey.core.config.ExportResult
import dev.mollikey.core.config.ImportResult
import dev.mollikey.app.ime.KeyboardView
import dev.mollikey.core.model.Asset
import dev.mollikey.core.model.EditorActionKind
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.runtime.PlatformPort
import dev.mollikey.core.validation.Issue
import dev.mollikey.core.validation.Severity

/** Authoring app: setup, keyboard choice with a live preview, and configuration editing with validation. */
class MainActivity : ComponentActivity() {
    /** D55: a file opened with MolliKey (a pack), waiting to be looked at and confirmed. */
    private val opened = mutableStateOf<android.net.Uri?>(null)

    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); opened.value = fileOf(intent) }
    /** A file opened with MolliKey (VIEW) or shared to it (SEND, D58). */
    private fun fileOf(intent: android.content.Intent?): android.net.Uri? = when (intent?.action) {
        android.content.Intent.ACTION_VIEW -> intent.data
        android.content.Intent.ACTION_SEND ->
            if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)
            else @Suppress("DEPRECATION") (intent.getParcelableExtra<android.os.Parcelable>(android.content.Intent.EXTRA_STREAM) as? android.net.Uri)
        else -> null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Readiness.strictModeIfDebuggable(this)
        super.onCreate(savedInstanceState)
        Readiness.mark("ACTIVITY_CREATED")
        val appContext = applicationContext
        val jsonDraft = ViewModelProvider(this, viewModelFactory {
            initializer {
                JsonDraftEditor(createSavedStateHandle()) { File(appContext.noBackupFilesDir, "json-editor-scratch.json") }
            }
        })[JsonDraftEditor::class.java]
        if (savedInstanceState == null) opened.value = fileOf(intent)
        setContent {
            MaterialTheme(colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    var repo by remember { mutableStateOf<Repository?>(null) }
                    LaunchedEffect(appContext) {
                        repo = withContext(Dispatchers.IO) { Readiness.timed("Repository.get") { Repository.get(appContext) } }
                    }
                    val loaded = repo
                    if (loaded == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Loading…") }
                    } else {
                        App(loaded, jsonDraft, opened.value) { handled ->
                            if (opened.value == handled) { opened.value = null; true } else false
                        }
                    }
                }
            }
        }
        Readiness.mark("CONTENT_SET")
        android.view.Choreographer.getInstance().postFrameCallback { Readiness.mark("APP_FIRST_FRAME") }
        // The first frame callback fires when a frame *starts*; this marks when content has actually been drawn.
        window.decorView.viewTreeObserver.addOnDrawListener(object : android.view.ViewTreeObserver.OnDrawListener {
            override fun onDraw() { Readiness.mark("APP_FIRST_DRAWN") }
        })
    }

    /** Readiness: the window has input focus, so the launch transition no longer holds the touches. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Readiness.mark("APP_WINDOW_FOCUSED")
    }

    /** Readiness: when the first touch actually reaches the app (compare with when it was sent). */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) Readiness.mark("APP_FIRST_POINTER")
        return super.dispatchTouchEvent(ev)
    }
}

internal enum class MainTab(val title: String, val icon: ImageVector) {
    KEYBOARDS("Keyboards", Icons.Filled.Keyboard), LIBRARY("Library", Icons.AutoMirrored.Filled.LibraryBooks)
}

/** Keep the open JSON buffer across activity recreation and process death, storing only small flags in SavedStateHandle. */
internal class JsonDraftEditor(
    private val savedState: SavedStateHandle,
    private val scratchFileProvider: () -> File? = { null },
) : ViewModel() {
    constructor(savedState: SavedStateHandle, scratchFile: File? = null) : this(savedState, { scratchFile })

    private val scratchLock = Any()
    private val scratchFile: File? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { scratchFileProvider() }
    data class Exit(val tab: MainTab?)

    var source by mutableStateOf<String?>(null)
    var text by mutableStateOf("")
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var issues by mutableStateOf<List<Issue>?>(null)
    var exit by mutableStateOf<Exit?>(null)
    var refusedExit by mutableStateOf<Exit?>(null)

    fun hasSavedScratch(): Boolean = savedState.get<Boolean>("hasScratch") == true

    fun readScratchText(): String? = synchronized(scratchLock) {
        if (hasSavedScratch()) runCatching { scratchFile?.takeIf { it.isFile }?.readText() }.getOrNull() else null
    }

    fun restoreFrom(loadedSource: String, recoveredScratch: String? = readScratchText()) {
        source = loadedSource
        if (recoveredScratch != null) {
            text = recoveredScratch
            savedState.get<String>("refusedTab")?.let { name ->
                refusedExit = Exit(if (name == "NONE") null else runCatching { MainTab.valueOf(name) }.getOrNull())
            }
            message = "Restored your unsaved edits."
            return
        }
        text = loadedSource
    }

    fun canPersistScratch(candidateText: String = text, baseSource: String? = source): Boolean =
        baseSource != null && candidateText != baseSource &&
            candidateText.encodeToByteArray().size <= ConfigurationService.MAX_CONFIG_BYTES

    fun persistScratchFile(candidateText: String = text, baseSource: String? = source): Boolean = synchronized(scratchLock) {
        val f = scratchFile ?: return false
        val dirty = baseSource != null && candidateText != baseSource
        if (!dirty) {
            runCatching { f.delete() }
            return false
        }
        val bytes = candidateText.encodeToByteArray()
        if (bytes.size > ConfigurationService.MAX_CONFIG_BYTES) return false
        return runCatching {
            val dir = f.parentFile
            dir?.mkdirs()
            val tmp = File.createTempFile("${f.name}.", ".tmp", dir)
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(f)) f.writeBytes(bytes)
            } finally {
                if (tmp.exists()) runCatching { tmp.delete() }
            }
            true
        }.getOrDefault(false)
    }

    fun markScratchSaved(wrote: Boolean, exitTab: Exit? = refusedExit) {
        savedState["hasScratch"] = wrote
        savedState["refusedTab"] = if (wrote) exitTab?.let { it.tab?.name ?: "NONE" } else null
    }

    fun persistScratch() {
        markScratchSaved(persistScratchFile())
    }

    fun clearScratch() {
        savedState["hasScratch"] = false
        savedState["refusedTab"] = null
        val onMain = runCatching { android.os.Looper.myLooper() == android.os.Looper.getMainLooper() }.getOrDefault(false)
        if (onMain) {
            viewModelScope.launch(Dispatchers.IO) { synchronized(scratchLock) { runCatching { scratchFile?.delete() } } }
        } else {
            synchronized(scratchLock) { runCatching { scratchFile?.delete() } }
        }
    }

    fun requestExit(config: ConfigurationService, tab: MainTab?) {
        if (busy || exit != null) return
        refusedExit = null
        val submitted = text
        val base = source
        if (base == null || submitted == base) {
            clearScratch()
            exit = Exit(tab)
            return
        }
        message = "Saving…"
        run {
            val (result, scratchWritten) = withContext(Dispatchers.IO) {
                val r = config.saveDraftJson(submitted)
                val persisted = r is CheckResult.SaveFailed || (r is CheckResult.Unreadable && !r.persisted)
                val wrote = if (persisted) persistScratchFile(submitted, base) else {
                    runCatching { scratchFile?.delete() }
                    false
                }
                r to wrote
            }
            // Clear busy before setting refusedExit so action buttons render enabled immediately.
            busy = false
            when (result) {
                is CheckResult.Checked -> {
                    savedState["hasScratch"] = false
                    savedState["refusedTab"] = null
                    exit = Exit(tab)
                }
                is CheckResult.Unreadable -> if (result.persisted) {
                    savedState["hasScratch"] = false
                    savedState["refusedTab"] = null
                    exit = Exit(tab)
                } else {
                    message = "${result.message}. Shorten the draft and try leaving again."
                    savedState["hasScratch"] = scratchWritten
                    savedState["refusedTab"] = if (scratchWritten) (tab?.name ?: "NONE") else null
                    refusedExit = Exit(tab)
                }
                CheckResult.SaveFailed -> {
                    message = "Could not save your changes. Your edits are still here. Try leaving again."
                    savedState["hasScratch"] = scratchWritten
                    savedState["refusedTab"] = if (scratchWritten) (tab?.name ?: "NONE") else null
                    refusedExit = Exit(tab)
                }
            }
        }
    }

    fun run(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                operation()
            } finally {
                busy = false
            }
        }
    }
}

/**
 * Two places (D45): **Keyboards**, where everything you build hangs (keyboard › group › key), and **Library**, the parts
 * they share. Setting MolliKey up sits on Keyboards until it is done. JSON is advanced and behind the ⋮ menu.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun App(repo: Repository, jsonDraft: JsonDraftEditor, opened: android.net.Uri? = null, onOpenedHandled: (android.net.Uri) -> Boolean = { true }) {
    SideEffect { Readiness.mark("APP_FIRST_COMPOSED") }   // readiness: composition done (drawing comes after)
    var tab by rememberSaveable { mutableStateOf(MainTab.KEYBOARDS) }
    var json by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val a = remember { Authoring(repo, scope) }
    LaunchedEffect(json) { if (!json) { a.load(); Readiness.mark("EDITOR_DRAFT_LOADED") } }
    val keyboards = remember { mutableStateListOf<Route>(Route.KeyboardsHome) }
    val library = remember { mutableStateListOf<Route>(Route.LibraryHome) }
    fun selectTab(target: MainTab) {
        a.say(null)
        // Tapping the current tab goes back to its start.
        if (tab == target) {
            val stack = if (target == MainTab.KEYBOARDS) keyboards else library
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
        }
        tab = target
    }
    val exit = jsonDraft.exit
    LaunchedEffect(exit) {
        if (exit != null) {
            json = false
            jsonDraft.source = null
            jsonDraft.text = ""
            jsonDraft.message = null
            jsonDraft.issues = null
            jsonDraft.refusedExit = null
            jsonDraft.exit = null
            exit.tab?.let(::selectTab)
        }
    }
    // D55: a pack opened with MolliKey is read and shown first (what it is, its licence, what it brings); nothing is
    // installed until the person says so.
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(opened) {
        val uri = opened ?: return@LaunchedEffect
        val bytes = withContext(Dispatchers.IO) { readPackLimited(context, uri, dev.mollikey.core.edit.PackArchive.MAX_BYTES.toInt()) }
        val result = bytes?.let { withContext(Dispatchers.Default) { dev.mollikey.core.edit.PackArchive.read(it) } }
        // Clearing the effect's key before suspending cancels its own load. Acknowledge only the request still pending,
        // after reading/parsing, with no suspension between acknowledgment and publishing the preview.
        if (!onOpenedHandled(uri)) return@LaunchedEffect
        when (val r = result) {
            null -> a.say("Could not open that file.")
            is dev.mollikey.core.edit.PackArchive.Read.Refused -> a.say("Not a pack MolliKey can use: " + r.problems.take(3).joinToString("; "))
            is dev.mollikey.core.edit.PackArchive.Read.Ok -> { tab = MainTab.LIBRARY; a.packOffer = bytes to r.pack }
        }
    }
    a.packOffer?.let { (bytes, p) ->
        val m = p.manifest
        val safeName = dev.mollikey.core.model.TextSanitizer.stripControlAndBidi(m.name).ifBlank { m.id }
        val safeDescription = m.description?.let(dev.mollikey.core.model.TextSanitizer::stripControlAndBidi)?.takeIf { it.isNotBlank() }
        val safeLicence = dev.mollikey.core.model.TextSanitizer.stripControlAndBidi(m.licence)
        val safeAttribution = m.attribution?.let(dev.mollikey.core.model.TextSanitizer::stripControlAndBidi)?.takeIf { it.isNotBlank() }
        val brings = listOfNotNull(
            p.workspace.keyboards.size.takeIf { it > 0 }?.let { "$it keyboard${if (it == 1) "" else "s"}" },
            p.workspace.languageProfiles.size.takeIf { it > 0 }?.let { "$it language${if (it == 1) "" else "s"}" },
            p.words.keys.takeIf { it.isNotEmpty() }?.let { "words (${it.joinToString()})" },
            p.assets.size.takeIf { it > 0 }?.let { "$it picture${if (it == 1) "" else "s"} or sound${if (it == 1) "" else "s"}" })
        AlertDialog(onDismissRequest = { a.packOffer = null },
            icon = { Icon(Icons.Filled.Inventory2, contentDescription = null) },
            title = { Text("$safeName · v${m.packVersion}") },
            text = { Text(listOfNotNull(safeDescription, "Brings: " + brings.joinToString().ifEmpty { "nothing" } + ".", "Licence: $safeLicence.", safeAttribution?.let { "By $it." })
                .joinToString("\n")) },
            confirmButton = { TextButton(onClick = { a.packOffer = null; scope.launch { installPack(a, bytes) } }) { Text("Install") } },
            dismissButton = { TextButton(onClick = { a.packOffer = null }) { Text("Cancel") } })
    }
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        Row(
            Modifier.fillMaxWidth().zIndex(1f).background(MaterialTheme.colorScheme.background).padding(start = 16.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("MolliKey", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            if (!json) HistoryButtons(a)
            var menu by remember { mutableStateOf(false) }
            Box {
                IconAction(Icons.Filled.MoreVert, "More options") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    // D54: built-ins back as the app ships them; your own keyboards and parts are untouched. Undoable.
                    DropdownMenuItem(enabled = !json, text = { Text("Restore built-ins") }, leadingIcon = { Icon(Icons.Filled.SettingsBackupRestore, contentDescription = null) },
                        onClick = { menu = false; a.perform("Restored the built-ins.") { a.config.restoreBuiltIns() } })
                    DropdownMenuItem(enabled = !json, text = { Text("Advanced: edit as JSON") }, leadingIcon = { Icon(Icons.Filled.DataObject, contentDescription = null) },
                        onClick = { menu = false; a.hideDraft(); json = true })
                }
            }
        }
        Box(Modifier.weight(1f).clipToBounds()) {
            val focusManager = LocalFocusManager.current
            val keyboardController = LocalSoftwareKeyboardController.current
            fun leaveJson(targetTab: MainTab?) {
                focusManager.clearFocus()
                keyboardController?.hide()
                jsonDraft.requestExit(repo.config, targetTab)
            }
            if (json) ConfigureScreen(repo, jsonDraft, onBack = { leaveJson(null) })
            else AuthoringTab(a, if (tab == MainTab.KEYBOARDS) keyboards else library)
        }
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        if (json) BackHandler { focusManager.clearFocus(); keyboardController?.hide(); jsonDraft.requestExit(repo.config, null) }
        if (!json) MessageBar(a)
        NavigationBar {
            MainTab.entries.forEach { t ->
                NavigationBarItem(selected = tab == t && !json, onClick = {
                    Readiness.mark("TAB_${t.name}")
                    if (json) {
                        focusManager.clearFocus(); keyboardController?.hide()
                        jsonDraft.requestExit(repo.config, t)
                    } else selectTab(t)
                }, icon = { Icon(t.icon, contentDescription = null) }, label = { Text(t.title) })
            }
        }
    }
}

/**
 * A tab's drill-down: its back stack, the draft, and a way out if the draft can't be used (D42). Above every screen but
 * the first, one "‹ Parent" row is both the way back and where you are (the breadcrumb).
 */
@Composable
private fun AuthoringTab(a: Authoring, stack: SnapshotStateList<Route>) {
    val state = a.draft ?: run { Text("Loading…", Modifier.padding(16.dp)); return }
    val ws = state.workspace
    if (ws == null || state.bundle == null) { DraftProblems(a, state); return }
    LaunchedEffect(state.notes) { if (state.notes.isNotEmpty()) a.say("Updated from an older version: " + state.notes.joinToString("; ") + ".") }
    fun go(r: Route) {
        if (r is Route.Key && r.spot != null) {
            val i = (stack.lastIndex downTo 0).firstOrNull { stack[it] is Route.Group }
            if (i != null) stack[i] = (stack[i] as Route.Group).copy(selectedCell = r.spot.row to r.spot.column)
        }
        a.say(null); stack.add(r)
    }
    fun back() { if (stack.size > 1) { a.say(null); stack.removeAt(stack.lastIndex) } }
    // After creating something it replaces its "New" screen, so Back returns to where you started.
    fun replace(r: Route) {
        // An isolated key now lives in its new local group. Back must not return to the shared original.
        if (r is Route.Key && r.spot?.keyboardId != null) {
            val i = (stack.lastIndex - 1 downTo 0).firstOrNull { stack[it] is Route.Group }
            if (i != null) stack[i] = Route.Group(r.spot.groupId, r.spot.keyboardId, r.spot.contextGroupId, r.sharedOrigin?.spot, r.spot.row to r.spot.column)
        }
        stack[stack.lastIndex] = r
    }
    BackHandler(enabled = stack.size > 1) { back() }
    Column {
        // Where you came from, and the way back there: one row (D45).
        // The parent's name is read now: the semantics block runs later, when the stack may already be shorter.
        val parent = stack.getOrNull(stack.lastIndex - 1)?.let { routeTitle(ws, it) }
        if (parent != null) TextButton(onClick = ::back, modifier = Modifier.padding(start = 4.dp).heightIn(min = 48.dp).semantics { contentDescription = "Back to $parent" }) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(parent, maxLines = 1)
        }
        Box(Modifier.weight(1f)) {
            when (val r = stack.last()) {
                Route.KeyboardsHome -> KeyboardsHome(a, ws, ::go)
                Route.Keys -> KeysLibrary(a, ws, ::go)
                Route.Groups -> GroupsLibrary(a, ws, ::go)
                is Route.Key -> {
                    val fallback = r.sharedOrigin?.takeIf { ws.buttons.none { b -> b.id == r.buttonId } }
                    KeyScreen(a, ws, fallback?.buttonId ?: r.buttonId, fallback?.spot ?: r.spot, ::go, ::replace, ::back, r.scopeConfirmed && fallback == null)
                }
                is Route.Group -> {
                    val fallback = r.sharedOrigin?.takeIf { ws.groups.none { g -> g.id == r.groupId } && ws.groupVariants.none { g -> g.id == r.groupId } }
                    GroupScreen(a, ws, fallback?.groupId ?: r.groupId, ::go, ::replace, ::back, r.keyboardId,
                        if (fallback != null) fallback.contextGroupId else r.contextGroupId, fallback?.let { it.row to it.column } ?: r.selectedCell)
                }
                is Route.Keyboard -> KeyboardScreen(a, ws, r.keyboardId, ::go, ::replace, ::back)
                is Route.NewKey -> if (r.voice) VoiceKeyScreen(a, ws, r.placeAt, ::back, ::replace) else NewKeyScreen(a, ws, r.placeAt, ::back, ::replace)
                is Route.NewGroup -> NewGroupScreen(a, ws, r.forKeyboard, ::back, ::replace)
                Route.NewKeyboard -> NewKeyboardScreen(a, ws, ::replace)
                Route.LibraryHome -> LibraryHome(ws, ::go)
                Route.DeviceServices -> DeviceServicesScreen(a, ws)
                Route.Settings -> SettingsScreen(a, ws)
                Route.Assets -> AssetsScreen(a, ws, ::back)
                Route.Styles -> StylesScreen(a, ws, ::back)
                Route.Feedback -> FeedbackScreen(a, ws, ::back)
                Route.Languages -> LanguagesScreen(a, ws, ::back)
                Route.Phrases -> PhrasesScreen(a, ws, ::back)
                Route.Words -> WordsScreen(a, ws)
                Route.Packs -> PacksScreen(a, ws)
            }
        }
    }
}

@Composable
private fun ConfigureScreen(repo: Repository, draft: JsonDraftEditor, onBack: () -> Unit) {
    if (draft.source == null) {
        fun readDraft() = draft.run {
            draft.message = null
            try {
                val (source, scratch) = withContext(Dispatchers.IO) { repo.config.draftJson() to draft.readScratchText() }
                draft.restoreFrom(source, scratch)
            } catch (_: java.io.IOException) {
                draft.message = "Could not read the saved draft. Check storage and try again."
            }
        }
        LaunchedEffect(draft) { if (draft.message == null) readDraft() }
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            ScreenHeader("Advanced: JSON", "For experts. Everything here can also be done in Keyboards and Library.", onBack = onBack)
            draft.message?.let { message ->
                Text(message)
                TextButton(
                    onClick = ::readDraft,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text("Try again") }
            }
        }
        return
    }
    var json by draft::text
    var message by draft::message
    val busy = draft.busy || draft.exit != null
    var issues by draft::issues
    var confirmReset by remember { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var hasValidationError by rememberSaveable { mutableStateOf(false) }
    val hasErrors = hasValidationError || issues?.any { it.severity == Severity.ERROR } == true
    val dirty = draft.source != null && json != draft.source
    val context = LocalContext.current
    // Import loads a file into the editor only; it is checked like any edit and never activated automatically.
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || busy) return@rememberLauncherForActivityResult
        draft.run {
            val (text, wrote) = withContext(Dispatchers.IO) {
                val read = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = input.readNBytesCompat(ConfigurationService.MAX_CONFIG_BYTES + 1)
                        if (bytes.size > ConfigurationService.MAX_CONFIG_BYTES) null else bytes.decodeToString()
                    }
                }.getOrNull()
                read to (read != null && draft.persistScratchFile(read, draft.source))
            }
            if (text == null) {
                hasValidationError = true
                message = "Could not import: the file is unreadable or larger than 2 MB."
            } else {
                json = text
                issues = null
                hasValidationError = false
                draft.markScratchSaved(wrote)
                message = "Imported into the editor. Check it, then activate."
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ScreenHeader(
            "Advanced: JSON",
            "Your keyboards are configuration. Edit it, check it, then activate it. The keyboard switches only if the whole configuration is valid. Everything here can also be done in Keyboards and Library.",
            onBack = onBack,
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Validation, compilation and storage run off the main thread; large configurations must not freeze the UI.
            OutlinedButton(enabled = !busy, modifier = Modifier.defaultMinSize(minHeight = 48.dp), onClick = {
                message = "Checking…"
                hasValidationError = false
                draft.run {
                    when (val r = withContext(Dispatchers.Default) { repo.config.check(json) }) {
                        is CheckResult.Checked -> {
                            issues = r.report.issues
                            hasValidationError = r.report.errors.isNotEmpty()
                            message = if (r.report.errors.isEmpty()) "No errors. ${r.report.issues.size} note(s)." else "${r.report.errors.size} error(s) must be fixed."
                        }
                        is CheckResult.Unreadable -> { issues = null; hasValidationError = true; message = r.message }
                        CheckResult.SaveFailed -> { issues = null; hasValidationError = true; message = "Could not save your changes. Try again." }
                    }
                }
            }) { Text("Check") }
            Button(enabled = !busy, modifier = Modifier.defaultMinSize(minHeight = 48.dp), onClick = {
                message = "Activating…"
                hasValidationError = false
                val submitted = json
                val edited = submitted != draft.source
                draft.run {
                    val (r, saved) = withContext(Dispatchers.IO) { repo.config.activateJson(submitted, edited) }
                    if (saved) {
                        draft.source = submitted
                        draft.refusedExit = null
                        draft.clearScratch()
                    }
                    when (r) {
                        is ActivateResult.Activated -> { issues = r.report.issues; hasValidationError = false; message = "Activated (generation ${r.generation})." }
                        is ActivateResult.Invalid -> { issues = r.report.issues; hasValidationError = true; message = "Not activated: ${r.report.errors.size} error(s). The previous keyboards are still active." }
                        is ActivateResult.Unreadable -> { issues = null; hasValidationError = true; message = "Not activated: ${r.message}" }
                        is ActivateResult.Failed -> {
                            issues = null
                            hasValidationError = true
                            message = when (r.storage) {
                                ActivateResult.StorageFailure.PUBLISH -> if (saved) r.message
                                else "Could not activate this draft. The keyboard still uses the previous version. Try Activate again."
                                else -> "${r.message} The previous keyboards are still active."
                            }
                        }
                    }
                }
            }) { Text("Activate") }
            TextButton(enabled = !busy, modifier = Modifier.defaultMinSize(minHeight = 48.dp), onClick = { confirmReset = true }) { Text("Reset…") }
            TextButton(enabled = !busy, modifier = Modifier.defaultMinSize(minHeight = 48.dp), onClick = { importer.launch(arrayOf("application/json", "text/plain")) }) { Text("Import…") }
            TextButton(modifier = Modifier.defaultMinSize(minHeight = 48.dp), onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_TEXT, json)
                context.startActivity(Intent.createChooser(send, "Share configuration"))
            }) { Text("Share…") }
        }
        if (message != null || hasErrors) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (hasErrors) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = if (hasErrors) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (hasErrors) Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    Text(
                        message ?: "${issues?.count { it.severity == Severity.ERROR } ?: 0} error(s) in configuration.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    if (dirty && !busy) {
                        TextButton(
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = "Revert JSON edits to saved draft" },
                            onClick = {
                                json = draft.source.orEmpty()
                                issues = null
                                hasValidationError = false
                                draft.refusedExit = null
                                draft.clearScratch()
                                message = "Reverted edits to the saved draft."
                            },
                        ) { Text("Revert") }
                    }
                }
            }
        }
        if (draft.refusedExit != null) {
            TextButton(enabled = !busy, modifier = Modifier.defaultMinSize(minHeight = 48.dp), onClick = { confirmDiscard = true }) { Text("Leave without saving…") }
        }
        LaunchedEffect(json, draft.source) {
            val base = draft.source ?: return@LaunchedEffect
            if (json != base) {
                kotlinx.coroutines.delay(250)
                val wrote = withContext(Dispatchers.IO) { draft.persistScratchFile(json, base) }
                draft.markScratchSaved(wrote)
            } else {
                draft.clearScratch()
            }
        }
        DisposableEffect(draft) {
            onDispose {
                val base = draft.source
                val textSnap = draft.text
                if (draft.exit == null && base != null && textSnap != base) {
                    val canSave = draft.canPersistScratch(textSnap, base)
                    draft.markScratchSaved(canSave)
                    if (canSave) {
                        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { draft.persistScratchFile(textSnap, base) }
                    }
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            issues?.takeIf { it.isNotEmpty() }?.let { list ->
                LazyColumn(Modifier.heightIn(max = 180.dp)) {
                    items(list) { i ->
                        val color = when (i.severity) {
                            Severity.ERROR -> MaterialTheme.colorScheme.error
                            Severity.WARNING -> MaterialTheme.colorScheme.tertiary
                            Severity.SUGGESTION -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text("${i.severity.name.lowercase().replaceFirstChar { it.uppercase() }} ${i.rule} · ${i.where}: ${i.message}", color = color,
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp))
                    }
                }
            }
            OutlinedTextField(json, { json = it; message = null; hasValidationError = false }, Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp), readOnly = busy,
                isError = hasErrors,
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                label = { Text("Configuration (JSON)") })
        }
    }
    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text("Discard these edits?") },
        text = { Text("The open edits will be lost. Your saved draft will still be there.") },
        confirmButton = { TextButton(onClick = {
            confirmDiscard = false
            draft.clearScratch()
            draft.exit = draft.refusedExit
        }) { Text("Discard and leave") } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
    )
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Reset to built-in keyboards?") },
        text = { Text("Replace this draft with the built-in keyboards and discard edits still open here. Your current keyboard stays active until you activate the new draft.") },
        confirmButton = { TextButton(onClick = {
            confirmReset = false
            draft.run {
                val result = withContext(Dispatchers.IO) { repo.config.resetDraft() }
                if (result.workspace == null) {
                    message = result.message ?: "Could not reset the draft. Try Reset again."
                } else {
                    val source = try {
                        withContext(Dispatchers.IO) { repo.config.draftJson() }
                    } catch (_: java.io.IOException) {
                        draft.source = null
                        json = ""
                        draft.refusedExit = null
                        issues = null
                        message = "The draft was reset. Could not load it from storage. Try again."
                        return@run
                    }
                    json = source
                    draft.source = json
                    draft.refusedExit = null
                    draft.clearScratch()
                    issues = null
                    hasValidationError = false
                    message = "Draft reset."
                }
            }
        }) { Text("Reset draft") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
    )
}

/** Reads at most [limit] bytes (InputStream.readNBytes needs API 33). */
internal fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
