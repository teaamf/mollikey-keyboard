package dev.mollikey.app

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import dev.mollikey.core.bridge.PluginProtocol

/**
 * Debug-only plugin (D56) with fixed answers, for the plugin Bridge tests: "hel" → "hello" (completion),
 * "teh" → "the" (correction), after "good" → "morning" (next word). Speaks only PluginProtocol, like any plugin app.
 */
class TestPluginService : Service() {
    companion object {
        /** Delivery count only: the binding-lifetime tests never retain or report a request's text. */
        var receivedRequestsForTest = 0
    }

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { m ->
        if (m.what != PluginProtocol.MSG_SUGGEST) return@Handler true
        receivedRequestsForTest++
        val word = m.data.getString(PluginProtocol.KEY_WORD).orEmpty().lowercase()
        val previous = m.data.getString(PluginProtocol.KEY_PREVIOUS)?.lowercase()
        val (texts, kinds) = when {
            word == "hel" -> listOf("hello") to listOf("COMPLETION")
            word == "teh" -> listOf("the") to listOf("CORRECTION")
            word.isEmpty() && previous == "good" -> listOf("morning") to listOf("NEXT_WORD")
            else -> emptyList<String>() to emptyList()
        }
        runCatching {
            m.replyTo?.send(Message.obtain(null, PluginProtocol.MSG_SUGGESTIONS).apply {
                arg1 = m.arg1
                data = Bundle().apply { putStringArrayList(PluginProtocol.KEY_TEXTS, ArrayList(texts)); putStringArrayList(PluginProtocol.KEY_KINDS, ArrayList(kinds)) }
            })
        }
        true
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder
}
