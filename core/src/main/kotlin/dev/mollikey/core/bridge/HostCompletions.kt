package dev.mollikey.core.bridge

/** Keep the editor's original completion objects. A click from an older render/field can never commit one. */
class HostCompletions<T> {
    private var epoch = 0L
    var items: List<T> = emptyList(); private set
    fun clear() { ++epoch; items = emptyList() }
    fun replace(values: List<T>) { clear(); items = values.take(16).toList() }
    fun action(item: T, commit: (T) -> Boolean): () -> Boolean {
        val mine = epoch
        return { if (mine != epoch || items.none { it === item }) false else commit(item).also { clear() } }
    }
}
