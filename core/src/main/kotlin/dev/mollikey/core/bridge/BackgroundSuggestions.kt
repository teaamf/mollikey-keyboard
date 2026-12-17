package dev.mollikey.core.bridge

import java.util.concurrent.Executors

/** One running calculation and one replaceable pending request. Never an unbounded queue of typed context. */
class BackgroundSuggestions(private val source: SuggestionProvider) : SuggestionProvider, AutoCloseable {
    override val info get() = source.info
    override fun availability() = source.availability()
    @Volatile private var workerThread: Thread? = null
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "MolliKey-words").apply { isDaemon = true; workerThread = this } }
    private val lock = Any()
    private var revision = 0L
    private var closed = false
    private var running = false
    private var pending: (() -> Unit)? = null

    override fun suggest(request: SuggestionRequest, reply: (List<Suggestion>) -> Unit) = synchronized(lock) {
        if (closed) return@synchronized
        val mine = ++revision
        if (running) { workerThread?.interrupt(); source.cancel() }
        pending = {
            try { if (synchronized(lock) { !closed && mine == revision }) source.suggest(request) { result ->
                if (synchronized(lock) { !closed && mine == revision }) reply(result)
            } } catch (_: Exception) { if (synchronized(lock) { !closed && mine == revision }) reply(emptyList()) }
        }
        if (!running) {
            running = true
            worker.execute {
                while (true) {
                    val task = synchronized(lock) { pending.also { pending = null; if (it == null) running = false } } ?: break
                    Thread.interrupted() // cancellation belongs to the previous calculation, not its replacement
                    task()
                }
            }
        }
    }

    override fun cancel() { synchronized(lock) { ++revision; pending = null; workerThread?.interrupt(); source.cancel() } }
    override fun close() {
        synchronized(lock) { closed = true; ++revision; pending = null }
        source.cancel(); worker.shutdownNow()
    }
}
