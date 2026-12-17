package dev.mollikey.app.ime

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Build
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import dev.mollikey.app.VariantBridge
import dev.mollikey.app.data.Repository
import dev.mollikey.core.assets.PathContainment
import dev.mollikey.core.model.Asset
import dev.mollikey.core.model.CursorDirection
import dev.mollikey.core.model.EditorActionKind
import dev.mollikey.core.model.TextSanitizer
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.runtime.PlatformPort
import kotlinx.coroutines.launch
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/** EditorPort over the current InputConnection. Never logs or stores text (SEC-001). */
class AndroidEditor(
    private val ic: () -> InputConnection?,
    private val info: () -> EditorInfo?,
    /** Current selection range tracked by the service, so checking for a selection never reads the selected text. */
    private val selection: () -> Pair<Int, Int>,
) : EditorPort {
    private data class BeforeRead(val connection: InputConnection?, val range: Pair<Int, Int>, val units: Int, val stable: Boolean)
    private var beforeRead: BeforeRead? = null
    override fun commitText(text: String) = ic()?.commitText(text, 1) ?: false
    override fun setComposingText(text: String) { ic()?.setComposingText(text, 1) }
    override fun finishComposingText() { ic()?.finishComposingText() }
    override fun textBeforeCursor(maxChars: Int): String {
        val connection = ic()
        val range = selection()
        val text = connection?.getTextBeforeCursor(maxChars, 0)?.toString()
        beforeRead = BeforeRead(connection, range, text?.length ?: 0,
            text != null && connection === ic() && range == selection() && range.first == range.second)
        return text.orEmpty()
    }
    override fun precedingReadIsCurrent(): Boolean = beforeRead?.let {
        it.stable && it.connection === ic() && it.range == selection()
    } ?: false
    override fun precedingReadContainsFieldStart(): Boolean? = beforeRead?.let {
        // Unknown bounds cannot prove that a short host reply reaches the start of the field.
        it.range.first >= 0 && it.range.first == it.units
    }
    override fun hasSelection() = selection().let { (a, b) -> a >= 0 && b >= 0 && a != b }
    override fun deleteSelection() { ic()?.commitText("", 1) }
    override fun deleteBefore(utf16Units: Int) { ic()?.deleteSurroundingText(utf16Units, 0) }
    override fun beginBatch() { ic()?.beginBatchEdit() }
    override fun endBatch() { ic()?.endBatchEdit() }
    /**
     * Sends the key events a hardware keyboard would, so the field applies its own directional semantics (visual
     * left/right, line up/down, Ctrl+Home/End for the whole text) and the IME never reads the text to compute offsets.
     */
    override fun moveCursor(direction: CursorDirection): Boolean = sendMovement(direction, extend = false)

    /**
     * Shift+movement, as on a hardware keyboard: the field keeps the selection's anchor and moves its extent.
     * Shift is pressed and released around the movement because Android's arrow-key handling reads Shift from the
     * text's meta state, not only from the event.
     */
    override fun extendSelection(direction: CursorDirection): Boolean = sendMovement(direction, extend = true)

    override fun selectAll(): Boolean = ic()?.performContextMenuAction(android.R.id.selectAll) ?: false

    private fun sendMovement(direction: CursorDirection, extend: Boolean): Boolean {
        val conn = ic() ?: return false
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val shift = if (extend) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        val (code, meta) = when (direction) {
            CursorDirection.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT to 0
            CursorDirection.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT to 0
            CursorDirection.UP -> KeyEvent.KEYCODE_DPAD_UP to 0
            CursorDirection.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN to 0
            CursorDirection.START -> KeyEvent.KEYCODE_MOVE_HOME to ctrl
            CursorDirection.END -> KeyEvent.KEYCODE_MOVE_END to ctrl
        }
        val now = SystemClock.uptimeMillis()
        fun event(action: Int, keyCode: Int, metaState: Int) = KeyEvent(now, now, action, keyCode, 0, metaState,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE)
        var ok = true
        if (extend) ok = conn.sendKeyEvent(event(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, shift))
        ok = conn.sendKeyEvent(event(KeyEvent.ACTION_DOWN, code, meta or shift)) and ok
        ok = conn.sendKeyEvent(event(KeyEvent.ACTION_UP, code, meta or shift)) and ok
        if (extend) ok = conn.sendKeyEvent(event(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0)) and ok
        return ok
    }

    override fun acceptsContent(mimeType: String): Boolean {
        val ei = info() ?: return false
        val normalized = mimeType.lowercase(java.util.Locale.ROOT)
        return sanitizedContentMimeTypes(ei).any { android.content.ClipDescription.compareMimeTypes(normalized, it) }
    }

    /**
     * Ctrl(+Shift)+key, pressed and released as on a hardware keyboard. Views (TextView's shortcut handling) and
     * Compose text fields both honour these; the result only says the events were delivered, not what the host did.
     */
    private fun sendShortcut(code: Int, shift: Boolean): Boolean {
        val conn = ic() ?: return false
        val ctrlMeta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val meta = ctrlMeta or (if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0)
        val now = SystemClock.uptimeMillis()
        fun event(action: Int, keyCode: Int, metaState: Int) = KeyEvent(now, now, action, keyCode, 0, metaState,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE)
        var ok = conn.sendKeyEvent(event(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, ctrlMeta))
        if (shift) ok = conn.sendKeyEvent(event(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, meta)) and ok
        ok = conn.sendKeyEvent(event(KeyEvent.ACTION_DOWN, code, meta)) and ok
        ok = conn.sendKeyEvent(event(KeyEvent.ACTION_UP, code, meta)) and ok
        if (shift) ok = conn.sendKeyEvent(event(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, ctrlMeta)) and ok
        ok = conn.sendKeyEvent(event(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0)) and ok
        return ok
    }

    override fun performAction(action: EditorActionKind): Boolean {
        // Undo and redo use the field's own history through the standard shortcuts (Ctrl+Z, Ctrl+Shift+Z); MolliKey
        // keeps none (D32). The context-menu route was rejected: a Compose field accepted it and did nothing.
        if (action == EditorActionKind.UNDO) return sendShortcut(KeyEvent.KEYCODE_Z, shift = false)
        if (action == EditorActionKind.REDO) return sendShortcut(KeyEvent.KEYCODE_Z, shift = true)
        // Clipboard commands are the field's own (Ctrl+C/X/V): the IME never uses the system clipboard API (D33).
        if (action == EditorActionKind.COPY) return sendShortcut(KeyEvent.KEYCODE_C, shift = false)
        if (action == EditorActionKind.CUT) return sendShortcut(KeyEvent.KEYCODE_X, shift = false)
        if (action == EditorActionKind.PASTE) return sendShortcut(KeyEvent.KEYCODE_V, shift = false)
        val ei = info() ?: return false
        val id = androidEditorAction(action, ei.imeOptions, isMultiLine) ?: return false
        return ic()?.performEditorAction(id) ?: false
    }

    override val enterActionLabel: String?
        get() {
            val ei = info() ?: return null
            val action = androidEditorAction(EditorActionKind.ENTER, ei.imeOptions, isMultiLine) ?: return null
            return ei.actionLabel?.toString()?.takeIf { it.isNotBlank() } ?: when (action) {
                EditorInfo.IME_ACTION_GO -> "Go"
                EditorInfo.IME_ACTION_SEARCH -> "Search"
                EditorInfo.IME_ACTION_SEND -> "Send"
                EditorInfo.IME_ACTION_NEXT -> "Next"
                EditorInfo.IME_ACTION_DONE -> "Done"
                EditorInfo.IME_ACTION_PREVIOUS -> "Previous"
                else -> null
            }
        }

    override val isMultiLine: Boolean
        get() = (info()?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0

    override val isSensitive: Boolean get() = isSensitive(info())
    /** D67 + N8: the field's own request for capitals at the start of sentences or words (CAP_SENTENCES / CAP_WORDS). */
    private val requestedCapsFlags: Int get() = (info()?.inputType ?: 0).let { t ->
        if (t and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT)
            t and (InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        else 0
    }
    override val wantsSentenceCaps: Boolean get() = requestedCapsFlags != 0

    private var capsInfo: EditorInfo? = null
    override fun sentenceCapsAtCursor(): Boolean? {
        val flags = requestedCapsFlags
        if (isSensitive || flags == 0) return null
        val field = info() ?: return null
        if (capsInfo !== field) {
            capsInfo = field
            if (selection() == (field.initialSelStart to field.initialSelEnd) && field.initialSelStart >= 0 &&
                field.initialCapsMode != 0) return true
        }
        return runCatching { ic()?.getCursorCapsMode(flags)?.let { it != 0 } }.getOrNull()
    }

    companion object {
        fun isSensitive(ei: EditorInfo?): Boolean =
            ei != null && isSensitiveInput(ei.inputType, ei.imeOptions)

        internal fun isSensitiveInput(inputType: Int, imeOptions: Int): Boolean {
            val cls = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            val password = (cls == InputType.TYPE_CLASS_TEXT && variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
                (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
            val noLearning = imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
            return password || noLearning
        }
    }
}

/** Editor action ID to dispatch for the active field. Null leaves the request to the caller's fallback policy. */
internal fun androidEditorAction(action: EditorActionKind, imeOptions: Int, multiline: Boolean): Int? {
    val advertised = imeOptions and EditorInfo.IME_MASK_ACTION
    return when (action) {
        EditorActionKind.ENTER -> advertised.takeUnless {
            multiline || imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 ||
                it == EditorInfo.IME_ACTION_NONE || it == EditorInfo.IME_ACTION_UNSPECIFIED
        }
        // A deliberate Send can be separate from Enter even when Android reserves Enter for a line break.
        EditorActionKind.SEND -> advertised.takeIf { it == EditorInfo.IME_ACTION_SEND }
        EditorActionKind.DONE -> EditorInfo.IME_ACTION_DONE
        EditorActionKind.GO -> EditorInfo.IME_ACTION_GO
        EditorActionKind.SEARCH -> EditorInfo.IME_ACTION_SEARCH
        EditorActionKind.NEXT -> EditorInfo.IME_ACTION_NEXT
        EditorActionKind.PREVIOUS -> EditorInfo.IME_ACTION_PREVIOUS
        EditorActionKind.UNDO, EditorActionKind.REDO, EditorActionKind.COPY, EditorActionKind.CUT, EditorActionKind.PASTE -> null
    }
}

/** Audio, speech, image commit and keyboard switching for the IME. Each reports failure instead of improvising. */
class AndroidPlatform(
    private val context: Context,
    private val repo: Repository,
    private val service: InputMethodService?,
    private val ic: () -> InputConnection?,
    private val info: () -> EditorInfo?,
) : PlatformPort {
    private val audioLock = Any()
    @Volatile private var player: MediaPlayer? = null
    @Volatile private var audioFocusRequest: android.media.AudioFocusRequest? = null
    private val audioGen = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var audioDestroyed = false
    private val audioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "MolliKey-audio").apply { isDaemon = true }
    }
    private val speechMain = android.os.Handler(android.os.Looper.getMainLooper())
    private val speech = OfflineSpeech(create = { ready ->
        object : OfflineSpeech.Engine {
            private val tts = TextToSpeech(context) { ready(it == TextToSpeech.SUCCESS) }
            override fun voices() = tts.voices.orEmpty().map {
                dev.mollikey.core.runtime.OfflineVoices.Voice(it.name, it.locale, it.isNetworkConnectionRequired,
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty())
            }
            override fun speak(text: String, voiceId: String, failed: () -> Unit): Boolean {
                val voice = tts.voices.orEmpty().firstOrNull { it.name == voiceId } ?: return false
                if (tts.setVoice(voice) != TextToSpeech.SUCCESS) return false
                tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {}
                    @Deprecated("Android callback")
                    override fun onError(utteranceId: String?) { failed() }
                })
                return tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "mollikey") == TextToSpeech.SUCCESS
            }
            override fun close() { tts.stop(); tts.shutdown() }
        }
    }, post = { speechMain.post(it) }, notice = ::notice)

    override fun playAudio(asset: Asset): Boolean {
        if (audioDestroyed) return false
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return false
        val userFile = if (asset.path.startsWith("builtin/")) null else (repo.assetFile(asset) ?: return false)
        val gen = audioGen.incrementAndGet()
        return try {
            audioExecutor.execute { playAudioOnWorker(gen, asset, userFile, am) }
            true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            false
        }
    }

    private fun playAudioOnWorker(gen: Long, asset: Asset, userFile: File?, am: AudioManager) {
        if (audioDestroyed || audioGen.get() != gen) return
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return
        releaseMediaPlayerOnly(am)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val focusReq = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { change ->
                if ((change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) &&
                    audioGen.get() == gen) {
                    releaseMediaPlayerOnly(am)
                }
            }
            .build()
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attrs)
            if (userFile == null) {
                context.assets.openFd(asset.path).use { mp.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            } else {
                mp.setDataSource(userFile.path)
            }
            if (audioDestroyed || audioGen.get() != gen) {
                mp.release()
                return
            }
            mp.prepare()
            if (audioDestroyed || audioGen.get() != gen) {
                mp.release()
                return
            }
            val granted = am.requestAudioFocus(focusReq)
            if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED || audioDestroyed || audioGen.get() != gen) {
                if (granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) runCatching { am.abandonAudioFocusRequest(focusReq) }
                mp.release()
                return
            }
            mp.setOnCompletionListener { completed ->
                val abandoned = synchronized(audioLock) {
                    if (player === completed) {
                        player = null
                        audioFocusRequest.also { audioFocusRequest = null }
                    } else null
                }
                abandoned?.let { runCatching { am.abandonAudioFocusRequest(it) } }
                runCatching { completed.release() }
            }
            mp.setOnErrorListener { errored, _, _ ->
                val abandoned = synchronized(audioLock) {
                    if (player === errored) {
                        player = null
                        audioFocusRequest.also { audioFocusRequest = null }
                    } else null
                }
                abandoned?.let { runCatching { am.abandonAudioFocusRequest(it) } }
                runCatching { errored.release() }
                true
            }
            synchronized(audioLock) {
                if (audioDestroyed || audioGen.get() != gen) {
                    runCatching { am.abandonAudioFocusRequest(focusReq) }
                    mp.release()
                    return
                }
                player = mp
                audioFocusRequest = focusReq
                mp.start()
            }
        } catch (_: Exception) {
            runCatching { mp.release() }
        }
    }

    private fun releaseMediaPlayerOnly(am: AudioManager?) {
        val oldPlayer: MediaPlayer?
        val oldFocus: android.media.AudioFocusRequest?
        synchronized(audioLock) {
            oldPlayer = player
            player = null
            oldFocus = audioFocusRequest
            audioFocusRequest = null
        }
        oldPlayer?.let { p -> runCatching { p.release() } }
        if (oldFocus != null && am != null) {
            runCatching { am.abandonAudioFocusRequest(oldFocus) }
        }
    }

    fun cancelPendingSpeech() { speech.cancelPending() }

    /**
     * Press feedback for audio and speech (D38). Each channel is attempted on its own and failures stay here: the
     * caller ignores the outcome, so feedback can never change what a key's action did. Speech and custom key sounds
     * are withheld in sensitive fields (passwords) to prevent audio fingerprinting.
     */
    override fun feedback(cue: dev.mollikey.core.resolve.FeedbackCue, soundAsset: Asset?) {
        if (VariantBridge.ACTIVE) VariantBridge.recordFeedback(this, cue)
        val sensitive = AndroidEditor.isSensitive(info())
        if (cue.sound) runCatching {
            if (sensitive || soundAsset == null || !playFeedbackSound(soundAsset)) playClick()
        }
        cue.spokenText?.let { text -> if (!sensitive) runCatching { speak(text, cue.languageTag) } }
    }

    override fun speak(text: String, languageTag: String?): Boolean {
        if (VariantBridge.ACTIVE) VariantBridge.recordSpeech(this, text)
        return speech.speak(text, languageTag)
    }

    /** A picture or a recording, sent the same way (D44): the field decides which types it accepts. */
    override fun commitMedia(asset: Asset): Boolean = commitImage(asset)

    /** Commits a file (picture or recording) through commitContent with a temporary read grant; fails if the field can't accept its type. */
    override fun commitImage(asset: Asset): Boolean {
        val ei = info() ?: return false; val conn = ic() ?: return false
        val normalizedMime = asset.mimeType.lowercase(java.util.Locale.ROOT)
        val accepted = sanitizedContentMimeTypes(ei).any { android.content.ClipDescription.compareMimeTypes(normalizedMime, it) }
        if (!accepted) return false
        val dir = try {
            val shared = File(context.cacheDir, "shared")
            PathContainment.requireContainedNoSymlinks(context.cacheDir, shared)
            if (!shared.isDirectory && !shared.mkdirs()) return false
            PathContainment.requireContainedNoSymlinks(context.cacheDir, shared)
        } catch (_: Exception) {
            return false
        }
        val safeId = asset.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(32).ifEmpty { "media" }
        val ext = normalizedMime.substringAfter('/', "bin")
            .filter { it in 'a'..'z' || it in '0'..'9' }
            .take(10)
            .ifEmpty { "bin" }
            .let { if (it == "mollikey") "bin" else it }
        val nonce = UUID.randomUUID().toString().replace("-", "").take(12)
        val tmp = try {
            PathContainment.requireContainedNoSymlinks(dir, File(dir, ".tmp-$nonce"))
        } catch (_: Exception) {
            return false
        }
        val target: File = try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = repo.openAsset(asset) ?: return false
            input.use { src ->
                tmp.outputStream().use { dst ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        dst.write(buf, 0, n)
                    }
                }
            }
            val sha12 = digest.digest().joinToString("") { "%02x".format(it) }.take(12)
            val candidate = PathContainment.requireContainedNoSymlinks(dir, File(dir, "${safeId}_${sha12}_${nonce}.$ext"))
            if (!tmp.renameTo(candidate)) {
                tmp.delete()
                return false
            }
            candidate
        } catch (_: Exception) {
            runCatching { tmp.delete() }
            return false
        }
        val uri = try {
            FileProvider.getUriForFile(context, context.packageName + ".files", target)
        } catch (_: Exception) {
            runCatching { target.delete() }
            return false
        }
        val label = TextSanitizer.stripControlAndBidi(asset.id).ifBlank { safeId }
        val content = InputContentInfoCompat(uri, android.content.ClipDescription(label, arrayOf(normalizedMime)), null)
        val committed = runCatching {
            InputConnectionCompat.commitContent(conn, ei, content, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        }.getOrDefault(false)
        if (!committed) {
            runCatching { context.revokeUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            runCatching { target.delete() }
        }
        return committed
    }

    /** Prune expired shared media files (>= 5 min old) off the main thread, preserving `.mollikey` share inputs. */
    fun pruneSharedMediaAsync() {
        if (audioDestroyed) return
        repo.background.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { pruneSharedMedia() }
        }
    }

    internal fun pruneSharedMedia(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = SHARED_MEDIA_TTL_MS,
    ): Int {
        val rawDir = File(context.cacheDir, "shared")
        if (!rawDir.exists() || Files.isSymbolicLink(rawDir.toPath()) || !rawDir.isDirectory) return 0
        val dir = runCatching { PathContainment.requireContainedNoSymlinks(context.cacheDir, rawDir) }.getOrNull() ?: return 0
        var evicted = 0
        for (entry in dir.listFiles().orEmpty()) {
            if (Files.isSymbolicLink(entry.toPath()) || !entry.isFile) continue
            if (entry.name.endsWith(".mollikey", ignoreCase = true)) continue
            val contained = runCatching { PathContainment.requireContainedNoSymlinks(dir, entry) }.getOrNull() ?: continue
            if (nowMs - contained.lastModified() >= maxAgeMs) {
                val uri = runCatching { FileProvider.getUriForFile(context, context.packageName + ".files", contained) }.getOrNull()
                if (contained.delete()) {
                    if (uri != null) {
                        runCatching { context.revokeUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    }
                    evicted++
                }
            }
        }
        return evicted
    }

    /** The phone's voice-typing keyboard, if one is turned on: an enabled input method with a "voice" subtype (D50). */
    private fun voiceIme(): Pair<android.view.inputmethod.InputMethodInfo, android.view.inputmethod.InputMethodSubtype>? {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        for (i in imm.enabledInputMethodList) {
            if (i.packageName == context.packageName) continue
            imm.getEnabledInputMethodSubtypeList(i, true).firstOrNull { it.mode == "voice" }?.let { return i to it }
        }
        return null
    }

    /** An installed voice keyboard that isn't turned on (Google voice typing usually ships off). */
    private fun voiceImeTurnedOff(): android.view.inputmethod.InputMethodInfo? {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        val on = imm.enabledInputMethodList.map { it.id }.toSet()
        return imm.inputMethodList.firstOrNull { i -> i.id !in on && i.packageName != context.packageName && (0 until i.subtypeCount).any { i.getSubtypeAt(it).mode == "voice" } }
    }

    /** Another keyboard that is turned on: most (Gboard included) have a microphone of their own. */
    private fun otherKeyboard(): android.view.inputmethod.InputMethodInfo? =
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .enabledInputMethodList.firstOrNull { it.packageName != context.packageName }

    override val voiceInputAvailable: Boolean get() = runCatching { voiceIme() != null || voiceImeTurnedOff() != null || otherKeyboard() != null }.getOrDefault(false)

    /**
     * Hand over to the phone's voice keyboard; it listens, MolliKey never does, and it returns to MolliKey when done.
     * Never a silent nothing: with voice typing installed but off, Android's keyboard settings open to turn it on; with
     * none, the other keyboard (with its own microphone) takes over, and the bar says so.
     */
    override fun switchToVoiceInput(): Boolean {
        val s = service ?: return false
        val (ime, subtype) = voiceIme() ?: run {
            voiceImeTurnedOff()?.let { off ->
                val opened = runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); true
                }.getOrDefault(false)
                notice("Turn on “${off.loadLabel(context.packageManager)}”, then tap the microphone again.")
                return opened
            }
            val other = otherKeyboard() ?: return false
            notice("Use the microphone on “${other.loadLabel(context.packageManager)}”.")
            return runCatching {
                if (Build.VERSION.SDK_INT >= 28) s.switchInputMethod(other.id)
                else {
                    val token = s.window?.window?.attributes?.token ?: return false
                    @Suppress("DEPRECATION") (context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                        .setInputMethod(token, other.id)
                }
                true
            }.getOrDefault(false)
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= 28) s.switchInputMethod(ime.id, subtype)
            else {
                val token = s.window?.window?.attributes?.token ?: return false
                @Suppress("DEPRECATION") (context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .setInputMethodAndSubtype(token, ime.id, subtype)
            }
            true
        }.getOrDefault(false)
    }

    /** Open MolliKey itself (D50). */
    override fun openMolliKey(): Boolean = runCatching {
        context.startActivity(android.content.Intent(context, dev.mollikey.app.ui.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        true
    }.getOrDefault(false)

    override fun switchToNextInputMethod(): Boolean {
        val s = service ?: return false
        return if (Build.VERSION.SDK_INT >= 28) s.switchToNextInputMethod(false)
        else { (context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showInputMethodPicker(); true }
    }

    /** Where the keyboard shows a notice itself (its bar): some phones hide a keyboard's toasts (MIUI). */
    var onNotice: ((String) -> Unit)? = null
    /** The keyboard's tools panel (D54). */
    var onShowTools: (() -> Unit)? = null
    /** Switch the active MolliKey keyboard in-place (N6a). */
    var onSwitchKeyboard: ((String) -> Boolean)? = null

    override fun notice(message: String) {
        if (VariantBridge.ACTIVE) VariantBridge.recordNotice(this, message)
        onNotice?.invoke(message) ?: Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    override fun showTools(): Boolean = onShowTools?.let { it(); true } ?: false

    override fun switchKeyboard(keyboardId: String): Boolean = onSwitchKeyboard?.invoke(keyboardId) ?: false

    fun playClick() { (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD) }

    /** Low-latency key sounds: loaded once per asset; returns false (caller plays the system click) until loaded. */
    private var soundPool: SoundPool? = null
    private val soundIds = HashMap<String, Int>()
    private val loadedSounds = HashSet<Int>()

    fun playFeedbackSound(asset: Asset): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return true  // silent/vibrate: no key sounds at all
        val pool = soundPool ?: SoundPool.Builder().setMaxStreams(4).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
            .also { p -> soundPool = p; p.setOnLoadCompleteListener { _, id, status -> if (status == 0) loadedSounds += id } }
        val key = asset.id + "|" + asset.path
        val id = soundIds[key] ?: loadSound(pool, asset)?.also { soundIds[key] = it } ?: return false
        return (id in loadedSounds && pool.play(id, 1f, 1f, 1, 0, 1f) != 0).also {
            if (it && VariantBridge.ACTIVE) VariantBridge.recordFeedbackSound(this, asset.id)
        }
    }

    private fun loadSound(pool: SoundPool, asset: Asset): Int? = try {
        if (asset.path.startsWith("builtin/")) context.assets.openFd(asset.path).use { pool.load(it, 1) }
        else {
            // Same safe-name, containment, and zero-symlink rule as shared images (SEC-003).
            val dir = PathContainment.requireContainedNoSymlinks(context.cacheDir, File(context.cacheDir, "sounds"))
            if (!dir.isDirectory && !dir.mkdirs()) return null
            PathContainment.requireNoSymlink(dir)
            val safeName = asset.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(48).ifEmpty { "sound" }
            val file = PathContainment.requireContainedNoSymlinks(dir, File(dir, safeName))
            repo.openAsset(asset)?.use { input -> file.outputStream().use { input.copyTo(it) } } ?: return null
            pool.load(file.path, 1)
        }
    } catch (e: Exception) { null }

    /** Whether speech, a key-sound pool, audio focus or a player is held now (created on first use, released by [release]). */
    val holdsMedia: Boolean get() = synchronized(audioLock) { player != null || audioFocusRequest != null } || speech.isOpen || soundPool != null

    /** Releases active media resources while keeping this [AndroidPlatform] reusable across hide/show cycles. */
    fun release() {
        audioGen.incrementAndGet()
        val am = runCatching { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
        releaseMediaPlayerOnly(am)
        speech.close()
        soundPool?.release(); soundPool = null; soundIds.clear(); loadedSounds.clear()
    }

    /** Final teardown when the IME service is destroyed; shuts down the background audio executor. */
    fun destroy() {
        audioDestroyed = true
        release()
        audioExecutor.shutdownNow()
    }

    companion object {
        internal const val SHARED_MEDIA_TTL_MS = 5 * 60 * 1000L
    }
}

private val MIME_PATTERN = Regex("""^[a-z0-9][a-z0-9!#$&^_.+-]{0,62}/(\*|[a-z0-9][a-z0-9!#$&^_.+-]{0,62})$""")
private const val MAX_CONTENT_MIME_TYPES = 32
private const val MAX_MIME_LENGTH = 128

internal fun sanitizeMimeTypes(raw: Array<out String?>?): List<String> {
    if (raw == null || raw.isEmpty()) return emptyList()
    val out = ArrayList<String>(minOf(raw.size, MAX_CONTENT_MIME_TYPES))
    for (entry in raw) {
        if (out.size >= MAX_CONTENT_MIME_TYPES) break
        if (entry == null || entry.length > MAX_MIME_LENGTH) continue
        val lower = entry.lowercase(java.util.Locale.ROOT)
        if (lower == "*/*" || MIME_PATTERN.matches(lower)) {
            out += lower
        }
    }
    return out
}

internal fun sanitizedContentMimeTypes(ei: EditorInfo?): List<String> {
    if (ei == null) return emptyList()
    val raw = try {
        EditorInfoCompat.getContentMimeTypes(ei)
    } catch (_: Exception) {
        return emptyList()
    }
    return sanitizeMimeTypes(raw)
}
