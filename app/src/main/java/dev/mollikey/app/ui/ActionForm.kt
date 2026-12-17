package dev.mollikey.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.mollikey.core.assets.AssetIngest
import dev.mollikey.core.edit.KeyAction
import dev.mollikey.core.model.AssetType
import dev.mollikey.core.model.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What a key does when tapped (D43, D44): the everyday choices in four labelled rows, then only the fields the chosen
 * one needs. The same form makes a key and edits one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActionForm(a: Authoring, ws: Workspace, action: KeyAction, label: String, onChange: (KeyAction) -> Unit) {
    var other by remember { mutableStateOf(false) }
    // The choices show while choosing; afterwards one line says what was chosen, and only its fields remain (D45).
    var choosing by remember { mutableStateOf(false) }
    fun pick(c: KeyAction) { onChange(c); choosing = false }
    @Composable
    fun Choice(title: String, icon: ImageVector, c: KeyAction, said: String = title, selected: Boolean = c::class == action::class, onClick: () -> Unit = { pick(c) }) =
        FilterChip(selected = selected, onClick = onClick, label = { Text(title) }, leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
            modifier = if (said != title) Modifier.semantics { contentDescription = said } else Modifier)
    @Composable
    fun RowOf(title: String, icon: ImageVector, info: String? = null, content: @Composable () -> Unit) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            info?.let { Info(it, title) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
    // Once chosen, one line with its symbol; the pencil opens the choices again.
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Icon(choiceIcon(action), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text(if (action is KeyAction.Other) action.describe(ws) else choiceTitle(action), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        IconAction(if (choosing) Icons.Filled.ExpandLess else Icons.Filled.Edit, if (choosing) "Close" else "Change") { choosing = !choosing }
    }
    if (choosing) {
        RowOf("Type", Icons.Filled.TextFields) {
            Choice("Text", Icons.Filled.TextFields, KeyAction.TypeText(label), onClick = { pick(action as? KeyAction.TypeText ?: KeyAction.TypeText(label)) })
            Choice("Space", Icons.Filled.SpaceBar, KeyAction.Space); Choice("Delete", Icons.AutoMirrored.Filled.Backspace, KeyAction.Delete)
            Choice("New line", Icons.AutoMirrored.Filled.KeyboardReturn, KeyAction.NewLine)
            Choice("Field action", Icons.AutoMirrored.Filled.KeyboardReturn, KeyAction.Enter)
        }
        RowOf("Send", Icons.AutoMirrored.Filled.Send, "Puts it into the chat or app you are typing in. Each app decides what it accepts.") {
            Choice("Message", Icons.AutoMirrored.Filled.Send, KeyAction.SendMessage, "Send message")
            Choice("Picture", Icons.Filled.Image, KeyAction.SendPicture(null), "Send a picture", onClick = { pick(action as? KeyAction.SendPicture ?: KeyAction.SendPicture(null)) })
            Choice("Recording", Icons.Filled.Mic, KeyAction.SendRecording(null), "Send a recording", onClick = { pick(action as? KeyAction.SendRecording ?: KeyAction.SendRecording(null, label)) })
        }
        RowOf("Aloud", Icons.AutoMirrored.Filled.VolumeUp, "Out loud on this phone, for people near you. Nothing is sent.") {
            Choice("Play", Icons.Filled.PlayArrow, KeyAction.PlayAloud(null), "Play a recording", onClick = { pick(action as? KeyAction.PlayAloud ?: KeyAction.PlayAloud(null)) })
            Choice("Say", Icons.Filled.RecordVoiceOver, KeyAction.SayAloud(label), "Say words", onClick = { pick(action as? KeyAction.SayAloud ?: KeyAction.SayAloud(label)) })
        }
        RowOf("Other", Icons.Filled.MoreHoriz) {
            Choice("Group", Icons.Filled.GridView, KeyAction.GoTo(null), "Go to a group", onClick = { pick(action as? KeyAction.GoTo ?: KeyAction.GoTo(null)) })
            Choice("Nothing", Icons.Filled.Block, KeyAction.Nothing)
            Choice("More", Icons.Filled.MoreHoriz, KeyAction.Other(null), "Something else", onClick = { choosing = false; other = true })
        }
    }
    Spacer(Modifier.height(4.dp))
    when (action) {
        is KeyAction.TypeText -> {
            var tfv by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(action.text)) }
            if (tfv.text != action.text) tfv = androidx.compose.ui.text.input.TextFieldValue(action.text, androidx.compose.ui.text.TextRange(action.text.length))
            OutlinedTextField(tfv, { tfv = it; onChange(KeyAction.TypeText(it.text)) }, label = { Text("Text") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().onFocusChanged { f ->
                    // Filled in from the label: selected on tap, so typing replaces it instead of adding to it.
                    if (f.isFocused) tfv = tfv.copy(selection = androidx.compose.ui.text.TextRange(0, tfv.text.length))
                })
        }
        is KeyAction.SayAloud -> OutlinedTextField(action.text, { onChange(KeyAction.SayAloud(it)) }, label = { Text("Words") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        is KeyAction.GoTo -> RowOf("Group", Icons.Filled.GridView) {
            (ws.groups.map { it.id } + ws.groupVariants.map { it.id }).forEach { id ->
                FilterChip(selected = action.groupId == id, onClick = { onChange(KeyAction.GoTo(id)) }, label = { Text(groupTitle(ws, id)) })
            }
        }
        is KeyAction.SendPicture -> {
            MediaChoice(a, ws, AssetType.IMAGE, action.assetId) { onChange(action.copy(assetId = it)) }
            FallbackField(action.fallbackText, "If the app can't take pictures, these words are typed instead (optional).") { onChange(action.copy(fallbackText = it)) }
        }
        is KeyAction.SendRecording -> {
            MediaChoice(a, ws, AssetType.AUDIO, action.assetId) { onChange(action.copy(assetId = it)) }
            PlayHereSwitch(action.playHere) { onChange(action.copy(playHere = it)) }
            FallbackField(action.fallbackText, "If the app can't take recordings, these words are typed instead. Each app decides what a keyboard may " +
                "put in it: many take pictures, few take recordings, so these words are what most chats will get.") { onChange(action.copy(fallbackText = it)) }
        }
        is KeyAction.PlayAloud -> {
            MediaChoice(a, ws, AssetType.AUDIO, action.assetId) { onChange(action.copy(assetId = it)) }
        }
        else -> {}
    }
    if (other) EffectDialog("Tap", (action as? KeyAction.Other)?.effect, ws, onDismiss = { other = false }) { e -> other = false; onChange(KeyAction.Other(e)) }
}

/** "Else type": the words used where the app refuses the picture or recording; the why waits behind ⓘ. */
@Composable
private fun FallbackField(text: String, info: String, onChange: (String) -> Unit) =
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        OutlinedTextField(text, onChange, singleLine = true, modifier = Modifier.weight(1f), label = { Text("Else type") },
            leadingIcon = { Icon(Icons.Filled.TextFields, contentDescription = null) })
        Info(info, "Else type")
    }

/** The chosen kind of action's symbol (D52). */
private fun choiceIcon(a: KeyAction): ImageVector = when (a) {
    is KeyAction.TypeText -> Icons.Filled.TextFields
    KeyAction.Space -> Icons.Filled.SpaceBar
    KeyAction.Delete -> Icons.AutoMirrored.Filled.Backspace
    KeyAction.NewLine, KeyAction.Enter -> Icons.AutoMirrored.Filled.KeyboardReturn
    KeyAction.SendMessage -> Icons.AutoMirrored.Filled.Send
    is KeyAction.SendPicture -> Icons.Filled.Image
    is KeyAction.SendRecording -> Icons.Filled.Mic
    is KeyAction.PlayAloud -> Icons.Filled.PlayArrow
    is KeyAction.SayAloud -> Icons.Filled.RecordVoiceOver
    is KeyAction.GoTo -> Icons.Filled.GridView
    KeyAction.Nothing -> Icons.Filled.Block
    is KeyAction.Other -> Icons.Filled.TouchApp
}

/** The chosen kind of action, as the one line shown when the choices are closed. */
private fun choiceTitle(a: KeyAction): String = when (a) {
    is KeyAction.TypeText -> "Types text"
    KeyAction.Space -> "Types a space"
    KeyAction.Delete -> "Deletes"
    KeyAction.NewLine -> "Inserts a new line"
    KeyAction.Enter -> "Uses the field action"
    KeyAction.SendMessage -> "Asks the app to send the message"
    is KeyAction.SendPicture -> "Sends a picture"
    is KeyAction.SendRecording -> "Sends a recording"
    is KeyAction.PlayAloud -> "Plays a recording"
    is KeyAction.SayAloud -> "Says words"
    is KeyAction.GoTo -> "Opens a group"
    KeyAction.Nothing -> "Does nothing yet"
    is KeyAction.Other -> "Something else"
}

/** A file's name for people: its given name, else its id made readable. */
internal fun assetTitle(a: dev.mollikey.core.model.Asset): String =
    a.name ?: a.id.substringAfterLast('/').replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }

/** Choose a picture or recording: one you have, a file, or (recordings) a new recording. A new one is named for you. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MediaChoice(a: Authoring, ws: Workspace, type: AssetType, selected: String?, startRecording: Boolean = false, onSelect: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var recording by remember { mutableStateOf(startRecording && type == AssetType.AUDIO && selected == null) }
    fun add(name: String, bytes: ByteArray) = a.perform("Added “$name”.", then = { r -> r.createdId?.let(onSelect) }) { a.config.addAsset(name, bytes) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(maxOf(AssetIngest.MAX_IMAGE_BYTES, AssetIngest.MAX_AUDIO_BYTES) + 1) } }.getOrNull()
            } ?: return@launch run { a.say("The file can't be read.") }
            val name = runCatching { context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }
                .getOrNull()?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: if (type == AssetType.AUDIO) "Sound" else "Picture"
            add(name, bytes)
        }
    }
    val mine = ws.assets.filter { if (type == AssetType.AUDIO) it.type == AssetType.AUDIO else it.type == AssetType.IMAGE || it.type == AssetType.ICON }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        mine.forEach { asset -> FilterChip(selected = selected == asset.id, onClick = { onSelect(asset.id) }, label = { Text(assetTitle(asset)) }) }
        if (type == AssetType.AUDIO) AssistChip(onClick = { recording = true }, label = { Text("Record") },
            leadingIcon = { Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(18.dp)) })
        AssistChip(onClick = { pick.launch(if (type == AssetType.AUDIO) arrayOf("audio/*") else arrayOf("image/png", "image/jpeg", "image/webp")) },
            label = { Text("File") }, leadingIcon = { Icon(Icons.Filled.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp)) },
            modifier = Modifier.semantics { contentDescription = "From a file" })
    }
    if (recording) RecordDialog(onDismiss = { recording = false }) { bytes ->
        recording = false
        add("Recording ${ws.assets.count { it.type == AssetType.AUDIO && it.name?.startsWith("Recording") == true } + 1}", bytes)
    }
}

/** Seconds as m:ss ("0:07", "1:00"). */
private fun clock(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

/**
 * Record a short sound with the microphone (D44), in the app only and only while the author holds this dialog open.
 * Opus in Ogg (small, and the format chat apps use for voice messages), up to a minute; the temporary file is deleted
 * when the dialog closes. Android 10 or later: older versions can't write Ogg/Opus, so a file is chosen instead.
 */
@Composable
internal fun RecordDialog(onDismiss: () -> Unit, onRecorded: (ByteArray) -> Unit) {
    val context = LocalContext.current
    val file = remember { File(context.cacheDir, "recording.ogg") }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var seconds by remember { mutableIntStateOf(0) }
    var hasTake by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val supported = Build.VERSION.SDK_INT >= 29

    fun stop() {
        recorder?.let { r -> runCatching { r.stop() }.onSuccess { hasTake = file.length() > 0 }.onFailure { problem = "Nothing was recorded. Try again." }; r.release() }
        recorder = null
    }
    fun start() {
        if (Build.VERSION.SDK_INT < 29) {
            problem = "Needs Android 10. Choose a file instead."
            return
        }
        player?.release(); player = null; file.delete(); hasTake = false; problem = null; seconds = 0
        recorder = runCatching {
            @Suppress("DEPRECATION") val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            r.setAudioSamplingRate(48000); r.setAudioEncodingBitRate(32000)
            r.setMaxDuration(AssetIngest.MAX_AUDIO_MS.toInt())   // the same minute that ingestion allows
            r.setOutputFile(file.path)
            r.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stop() }
            r.prepare(); r.start(); r
        }.getOrElse { problem = "The microphone can't be used right now."; null }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else problem = "MolliKey may not use the microphone. You can allow it in Android's settings, or choose a file instead."
    }
    LaunchedEffect(recorder) { while (recorder != null) { delay(1000); seconds++ } }
    DisposableEffect(Unit) { onDispose { runCatching { recorder?.stop() }; recorder?.release(); player?.release(); file.delete() } }

    AlertDialog(onDismissRequest = { stop(); onDismiss() }, icon = { Icon(Icons.Filled.Mic, contentDescription = null) },
        title = { Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Record"); Info("Tap the microphone and speak; up to one minute. Nothing is recorded until you do, and the keyboard itself never listens.", "Record")
        } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    !supported -> Text("Needs Android 10. Choose a file instead.")
                    recorder != null -> Text("\u25CF ${clock(seconds)} / 1:00", color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { contentDescription = "Recording, $seconds seconds" })
                    hasTake -> Text("\u2713 ${clock(seconds)}", modifier = Modifier.semantics { contentDescription = "Recorded" })
                    else -> {}
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (supported) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (recorder == null) Button(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
                        else permission.launch(Manifest.permission.RECORD_AUDIO)
                    }, modifier = Modifier.semantics { contentDescription = if (hasTake) "Record again" else "Record" }) {
                        Icon(Icons.Filled.Mic, contentDescription = null); if (hasTake) Text(" \u21BB")
                    }
                    else Button(onClick = { stop() }, modifier = Modifier.semantics { contentDescription = "Stop" }) { Icon(Icons.Filled.Stop, contentDescription = null) }
                    if (hasTake && recorder == null) OutlinedButton(onClick = {
                        player?.release(); player = runCatching { MediaPlayer().apply { setDataSource(file.path); prepare(); start() } }.getOrNull()
                    }, modifier = Modifier.semantics { contentDescription = "Listen" }) { Icon(Icons.Filled.PlayArrow, contentDescription = null) }
                }
            }
        },
        confirmButton = { TextButton(enabled = hasTake && recorder == null, onClick = { onRecorded(file.readBytes()) }) { Icon(Icons.Filled.Check, contentDescription = null); Text(" Use") } },
        dismissButton = { TextButton(onClick = { stop(); onDismiss() }) { Text("Cancel") } })
}

/** D73: also play the recording on this phone as it is sent: the person pressing hears what they said. */
@Composable
internal fun PlayHereSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
        Text("Play it on this phone", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 8.dp).weight(1f))
        androidx.compose.material3.Switch(on, onChange, modifier = Modifier.semantics { contentDescription = "Play it on this phone" })
    }
}
