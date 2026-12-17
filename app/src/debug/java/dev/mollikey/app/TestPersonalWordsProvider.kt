package dev.mollikey.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/** Synthetic vocabulary only, in memory. Exists only in debug APKs; never proxies the device user's dictionary. */
class TestPersonalWordsProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "vnd.android.cursor.dir/vnd.mollikey.testwords"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        lastLocales = selectionArgs.orEmpty().toList()
        if (mode == "denied") throw SecurityException("fixture denial")
        if (mode == "null") return null
        val cursor = object : MatrixCursor(projection ?: arrayOf("word", "frequency", "locale")) {
            override fun close() { super.close(); closes++ }
        }.apply { synchronized(rows) { rows.filter { it.getAsString("locale") == null || it.getAsString("locale") in selectionArgs.orEmpty() }
            .forEach { row -> addRow(columnNames.map { row[it] }.toTypedArray()) } } }
        val hook = beforeReturn; beforeReturn = null
        try { hook?.invoke(); return cursor } catch (t: Throwable) { cursor.close(); throw t }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri { synchronized(rows) { rows += ContentValues(values) }; context!!.contentResolver.notifyChange(uri, null); return uri }
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        val n = synchronized(rows) { rows.size.also { rows.clear() } }; context!!.contentResolver.notifyChange(uri, null); return n
    }
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        val count = synchronized(rows) { rows.forEach { it.putAll(values) }; rows.size }
        context!!.contentResolver.notifyChange(uri, null); return count
    }
    companion object {
        private val rows = mutableListOf<ContentValues>()
        @Volatile var mode = "ok"
        @Volatile var closes = 0
        @Volatile var lastLocales: List<String> = emptyList()
        @Volatile var beforeReturn: (() -> Unit)? = null
    }
}
