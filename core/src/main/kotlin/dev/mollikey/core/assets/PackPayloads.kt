package dev.mollikey.core.assets

import dev.mollikey.core.model.InstalledPack
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Storage is staged before configuration is saved; a failure must leave the previous draft usable. */
fun interface PackPayloadStore {
    fun stage(pack: InstalledPack, words: Map<String, String>, lexicons: Map<String, String>)
}

object PackPayloads {
    val DIGEST = Regex("^[0-9a-f]{64}$")
    val PACK_ID = Regex("^[a-z0-9][a-z0-9._-]{0,80}$")

    /** Length-framed, sorted entries: neither map order nor ambiguous separators can alias different content. */
    fun digest(words: Map<String, String>, lexicons: Map<String, String>): String {
        val hash = MessageDigest.getInstance("SHA-256")
        fun add(text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            hash.update(ByteBuffer.allocate(4).putInt(bytes.size).array()); hash.update(bytes)
        }
        for ((kind, entries) in listOf("words" to words, "lexicons" to lexicons)) {
            add(kind); add(entries.size.toString())
            for ((key, text) in entries.toSortedMap()) { add(key); add(text) }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
}

/** A load may finish after a newer request. Only the newest request may publish a dictionary. */
class LatestPublication<T>(private val publish: (T) -> Unit) {
    private var revision = 0L
    @Synchronized fun request(): Long = ++revision
    @Synchronized fun isCurrent(ticket: Long): Boolean = ticket == revision
    @Synchronized fun publishIfCurrent(ticket: Long, value: T): Boolean {
        if (ticket != revision) return false
        publish(value); return true
    }
}
