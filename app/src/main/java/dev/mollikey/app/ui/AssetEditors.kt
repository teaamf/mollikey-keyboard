package dev.mollikey.app.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.mollikey.app.data.Repository
import dev.mollikey.core.assets.AssetIngest
import dev.mollikey.core.config.ConfigurationService
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.edit.AssetUsage
import dev.mollikey.core.model.AssetType
import dev.mollikey.core.model.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The asset manager (Asset slice, D40). A picked file is read once, checked from its bytes, and copied into MolliKey's
 * own store; the asset never refers to where it came from. Shared-object rules as elsewhere: rename edits the one
 * record, "Replace shared file…" changes every user (usage is shown first), "Make a separate copy" makes a separate
 * asset, and deleting is refused while anything uses the asset.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssetsInspector(
    repo: Repository, config: ConfigurationService, ws: Workspace, modifier: Modifier,
    perform: (String, () -> EditResult) -> Unit, onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val usages by produceState<Map<String, AssetUsage>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { config.assetUsages() } }
    // Through the one authoring path, so each change is named for undo, the undo buttons refresh and the keyboard gets it.
    fun run(done: String, command: () -> EditResult) = perform(done, command)
    /** The picked file's bytes, read off the main thread with a bound (a little over the largest accepted file). */
    suspend fun read(uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
        val limit = maxOf(AssetIngest.MAX_IMAGE_BYTES, AssetIngest.MAX_AUDIO_BYTES) + 1
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(limit) } }.getOrNull()
    }
    fun displayName(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "New asset"

    var naming by remember { mutableStateOf<Pair<String, ByteArray>?>(null) }      // suggested name + bytes awaiting a name
    var replacing by remember { mutableStateOf<String?>(null) }                      // asset id whose file is being replaced
    var confirmReplace by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }

    val pickNew = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch { val bytes = read(uri) ?: return@launch onMessage("The file can't be read."); naming = displayName(uri) to bytes }
    }
    val pickReplacement = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = replacing; replacing = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch { val bytes = read(uri) ?: return@launch onMessage("The file can't be read."); run("Shared file replaced.") { config.replaceAssetFile(target, bytes) } }
    }

    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) {
            IconTextAction(Icons.Filled.AddPhotoAlternate, "Picture", "Add image") { pickNew.launch(arrayOf("image/png", "image/jpeg", "image/webp")) }
            IconTextAction(Icons.Filled.LibraryMusic, "Sound", "Add sound") { pickNew.launch(arrayOf("audio/*")) }
            Info("Pictures and sounds keys can show, play or send. A picked file is copied into MolliKey; the original isn't needed afterwards. " +
                "Images: PNG, JPEG or WebP up to ${AssetIngest.MAX_IMAGE_BYTES / 1024 / 1024} MB and ${AssetIngest.MAX_IMAGE_SIDE}\u00D7${AssetIngest.MAX_IMAGE_SIDE}. " +
                "Sounds: WAV, OGG, MP3 or M4A up to ${AssetIngest.MAX_AUDIO_BYTES / 1024 / 1024} MB.", "Pictures & sounds")
        }
        HorizontalDivider()
        ws.assets.forEach { a ->
            val u = usages[a.id]
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (a.type != AssetType.AUDIO) {
                    val bmp = remember(a.id, a.path) { repo.bitmap(a) }
                    if (bmp != null) Image(bmp.asImageBitmap(), contentDescription = assetTitle(a), modifier = Modifier.size(40.dp))
                    else Box(Modifier.size(40.dp))
                } else Text("♪", style = MaterialTheme.typography.titleLarge, modifier = Modifier.width(40.dp))
                Column(Modifier.weight(1f)) {
                    Text(assetTitle(a), style = MaterialTheme.typography.titleSmall)
                    Text((if (a.type == AssetType.AUDIO) "sound" else "picture") + " · " + (if (a.isUserFile) "your file, ${(a.size ?: 0) / 1024} KB" else if (a.path.startsWith("builtin/")) "built in" else "outside MolliKey's store") +
                        " · " + (u?.let { it.describe() + (if (it.users.isNotEmpty()) " across ${it.keyboards.size} keyboard${if (it.keyboards.size == 1) "" else "s"}" else "") } ?: "counting uses…"),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            // Built-in files ship with the app: renamed like any other (D57), but not replaced or deleted.
            val builtIn = a.path.startsWith("builtin/")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = { renaming = a.id }) { Text("Rename…") }
                if (a.isUserFile) TextButton(onClick = { confirmReplace = a.id }) { Text("Replace the file…") }
                TextButton(onClick = { run("Made your own copy of “${assetTitle(a)}”.") { config.copyAsset(a.id) } }) { Text("Make a separate copy") }
                if (!builtIn) TextButton(onClick = { confirmDelete = a.id }) { Text("Delete…") }
            }
        }
    }

    naming?.let { (suggested, bytes) ->
        NameDialog("Name it", initial = suggested, onDismiss = { naming = null }) { name ->
            naming = null
            run("Added '$name'.") { config.addAsset(name, bytes) }
        }
    }
    renaming?.let { id ->
        val a = ws.assets.firstOrNull { it.id == id }
        NameDialog("Rename", initial = a?.name ?: id, onDismiss = { renaming = null }) { name -> renaming = null; run("Renamed.") { config.renameAsset(id, name) } }
    }
    confirmReplace?.let { id ->
        val a = ws.assets.firstOrNull { it.id == id }
        AlertDialog(onDismissRequest = { confirmReplace = null }, title = { Text("Replace shared file?") },
            text = { Text("'${a?.name ?: id}' is ${usages[id]?.describe() ?: "counting uses…"}. A new file changes all of them. " +
                "To change only one use, create an independent copy instead.") },
            confirmButton = { TextButton(onClick = {
                confirmReplace = null; replacing = id
                pickReplacement.launch(if (a?.type == AssetType.AUDIO) arrayOf("audio/*") else arrayOf("image/png", "image/jpeg", "image/webp"))
            }) { Text("Choose the new file…") } },
            dismissButton = { TextButton(onClick = { confirmReplace = null }) { Text("Cancel") } })
    }
    confirmDelete?.let { id ->
        val a = ws.assets.firstOrNull { it.id == id }
        AlertDialog(onDismissRequest = { confirmDelete = null }, title = { Text("Delete '${a?.name ?: id}'?") },
            text = { Text(if (usages[id]?.users?.isNotEmpty() == true) "It is ${usages[id]!!.describe()}, so it can't be deleted until those use something else."
                else "Its record and its file in MolliKey are removed.") },
            confirmButton = { TextButton(enabled = usages[id]?.users?.isEmpty() == true, onClick = { confirmDelete = null; run("Deleted.") { config.deleteAsset(id) } }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } })
    }
}
