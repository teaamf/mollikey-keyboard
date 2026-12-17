package dev.mollikey.core.runtime

/**
 * Everything switched on for a while, and the one way to switch each thing off again (D51; the "revertible effects"
 * idea of the Cordis paper). Whatever is acquired is held here with its inverse; [close] runs every inverse, newest
 * first, each even if another fails, so nothing is left on: for privacy (no watcher or connection outlives its use)
 * and for the battery. Something held after the lifetime closed is switched off at once. Not thread-safe: one owner.
 */
class Lifetime {
    private class Held(val name: String, val off: () -> Unit)
    private val held = ArrayDeque<Held>()
    var isOpen = true; private set

    /** Hold [thing], switched on by the caller, with how to switch it off; returns [thing]. */
    fun <T> hold(name: String, thing: T, off: (T) -> Unit): T {
        val h = Held(name) { off(thing) }
        if (isOpen) held.addLast(h) else runCatching { h.off() }
        return thing
    }

    /** Hold an action to run when the lifetime closes. */
    fun onClose(name: String, off: () -> Unit) { hold(name, Unit) { off() } }

    /** What is still switched on, oldest first (names only). */
    val names: List<String> get() = held.map { it.name }

    /** Switch everything off, newest first; a failure in one doesn't stop the others. Closing twice does nothing. */
    fun close(): List<Throwable> {
        if (!isOpen) return emptyList()
        isOpen = false
        val failures = mutableListOf<Throwable>()
        while (held.isNotEmpty()) runCatching { held.removeLast().off() }.exceptionOrNull()?.let { failures += it }
        return failures
    }
}
