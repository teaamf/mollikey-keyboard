package dev.mollikey.app.ime

import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock

/**
 * What was copied recently, shown as chips in the bar (D50). The owner's line: a preview is important, without changing
 * the keyboard's philosophy. So: read only to show it here; kept in memory only (never written, sent or logged, gone
 * when the keyboard's process ends); never items Android marks sensitive (passwords copied from a password manager);
 * the newest few, each for [TTL_MS]. Whether to show them at all, and never in sensitive fields, is the caller's.
 */
class RecentClips internal constructor(
    private val source: Source,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    constructor(
        context: Context,
        clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    ) : this(AndroidSource(context), clockMs)

    internal data class ClipMeta(val isSensitive: Boolean, val timestamp: Long)
    internal data class ClipPayload(val isSensitive: Boolean, val text: String?)
    internal interface Source {
        fun description(): ClipMeta?
        fun primaryClipPayload(): ClipPayload?
        fun addListener(onChange: () -> Unit): Any?
        fun removeListener(token: Any)
    }

    private class AndroidSource(private val context: Context) : Source {
        override fun description(): ClipMeta? {
            val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
            val desc = runCatching { cm.primaryClipDescription }.getOrNull() ?: return null
            return ClipMeta(desc.extras?.getBoolean(SENSITIVE) == true, desc.timestamp)
        }

        override fun primaryClipPayload(): ClipPayload? {
            val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
            val clip = runCatching { cm.primaryClip }.getOrNull() ?: return null
            val sensitive = clip.description?.extras?.getBoolean(SENSITIVE) == true
            val text = (0 until clip.itemCount).firstNotNullOfOrNull { i ->
                clip.getItemAt(i)?.text?.toString()?.takeIf { it.isNotBlank() }
            }
            return ClipPayload(sensitive, text)
        }

        override fun addListener(onChange: () -> Unit): Any {
            val l = ClipboardManager.OnPrimaryClipChangedListener { onChange() }
            runCatching { context.getSystemService(ClipboardManager::class.java)?.addPrimaryClipChangedListener(l) }
            return l
        }

        override fun removeListener(token: Any) {
            val l = token as? ClipboardManager.OnPrimaryClipChangedListener ?: return
            runCatching { context.getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(l) }
        }
    }

    data class Clip(val text: String, val at: Long) {
        /** A short one-line preview: never the whole thing on screen. */
        val preview: String get() = text.replace(Regex("\\s+"), " ").trim().let { if (it.length > 28) it.take(27) + "…" else it }
    }

    private val history = ClipHistory(clockMs)
    private var listener: Any? = null
    private var lastTimestamp: Long = 0L

    /** Watch for new copies (Android tells the keyboard in use); [onChange] runs after each one is taken in. */
    fun start(canCapture: () -> Boolean = { true }, onChange: () -> Unit) {
        if (listener != null) return
        listener = source.addListener {
            if (!canCapture()) return@addListener
            capture()
            onChange()
        }
    }

    /** Whether a watcher is registered with Android now. */
    val isWatching: Boolean get() = listener != null

    /** Stop watching and forget everything. */
    fun stop() {
        listener?.let { source.removeListener(it) }
        listener = null
        lastTimestamp = 0L
        history.clear()
    }

    /** Look at the clipboard now and keep its text if it's new and not marked sensitive. */
    fun capture() {
        val meta = source.description() ?: return
        if (meta.isSensitive) return
        if (meta.timestamp != 0L && meta.timestamp == lastTimestamp) return
        val payload = source.primaryClipPayload() ?: return
        if (meta.timestamp != 0L) lastTimestamp = meta.timestamp
        if (payload.isSensitive) return
        val text = payload.text?.takeIf { it.isNotBlank() } ?: return
        history.record(text)
    }

    /** The clips still worth offering, newest first. */
    fun current(): List<Clip> = history.current()

    fun clear() {
        lastTimestamp = 0L
        history.clear()
    }

    companion object {
        /** ClipDescription.EXTRA_IS_SENSITIVE (API 33); password managers set it on older Android too. */
        private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
        private const val MAX = 3
        const val TTL_MS = 60 * 60 * 1000L
    }

    /** Bounded, TTL-evicted in-memory history shared by RecentClips (N12: pure-JVM testable clock). */
    internal class ClipHistory(private val clockMs: () -> Long) {
        private val clips = ArrayDeque<Clip>()

        fun record(text: String) {
            if (clips.firstOrNull()?.text == text) return
            clips.removeAll { it.text == text }
            clips.addFirst(Clip(text, clockMs()))
            while (clips.size > MAX) clips.removeLast()
        }

        fun current(): List<Clip> {
            val now = clockMs()
            clips.removeAll { now - it.at > TTL_MS }
            return clips.toList()
        }

        fun clear() = clips.clear()
    }
}
