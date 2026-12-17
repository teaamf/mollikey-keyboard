package dev.mollikey.app

import android.app.Application
import dev.mollikey.app.data.Repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Owns process-lifetime data without retaining an activity or a keyboard service in a static field. */
class MolliKeyApplication : Application() {
    val repository: Repository by lazy { Repository(this) }
    private val preloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Warm file paths, preferences, configuration, and Pinyin stores off the main thread before MainActivity enters onCreate.
        preloadScope.launch { repository.warmUp() }
    }
}
