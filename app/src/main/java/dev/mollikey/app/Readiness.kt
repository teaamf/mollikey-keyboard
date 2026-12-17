package dev.mollikey.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Looper
import android.os.Process
import android.os.StrictMode
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Start-up and input readiness markers, measured from process start. Two separate timelines: the authoring app
 * (ACTIVITY_CREATED … APP_READY … APP_FIRST_POINTER) and the IME (IME_CREATED … IME_READY … IME_FIRST_POINTER). Each mark is logged once with
 * its time and whether it ran on the main thread (tag "MolliKeyReady"); tests wait for a mark instead of sleeping.
 * [timed] logs main-thread work longer than one frame. Nothing here records text.
 */
object Readiness {
    private const val TAG = "MolliKeyReady"
    private val reached = ConcurrentHashMap<String, Long>()

    private fun sinceStart() = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
    private val onMain get() = Looper.myLooper() == Looper.getMainLooper()

    /**
     * READY means input can actually land, not just that something was drawn: a drawn window can still be behind the
     * launch transition (the system then drops the touch, "NOT_DELIVERED"), so focus/shown is required too.
     */
    private val composites = mapOf(
        "APP_READY" to listOf("APP_FIRST_DRAWN", "APP_WINDOW_FOCUSED"),
        "IME_READY" to listOf("IME_KEYS_LAID_OUT", "IME_WINDOW_SHOWN"),
    )

    fun mark(name: String) {
        val t = sinceStart()
        if (reached.putIfAbsent(name, t) != null) return
        Log.i(TAG, "$name +${t}ms${if (onMain) " main" else ""}")
        composites.forEach { (ready, parts) -> if (name in parts && parts.all { reached.containsKey(it) }) mark(ready) }
    }

    fun reached(name: String) = reached.containsKey(name)

    /** Debuggable builds only: a diagnostic line for test harnesses (layout facts, never typed text). */
    fun debugNote(context: Context, message: String) {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) Log.i(TAG, message)
    }

    /** The marks reached so far, in time order: for a failing test's report. */
    fun timeline(): String = reached.entries.sortedBy { it.value }.joinToString(" → ") { "${it.key}+${it.value}ms" }

    /** Run [block]; if it blocks the main thread for longer than a frame, log how long. */
    inline fun <T> timed(name: String, block: () -> T): T {
        val t0 = SystemClock.elapsedRealtime()
        try { return block() } finally {
            val d = SystemClock.elapsedRealtime() - t0
            if (Looper.myLooper() == Looper.getMainLooper() && d > 16) Log.w("MolliKeyReady", "$name blocked the main thread for ${d}ms")
        }
    }

    /** Debuggable builds only: report disk access and slow calls on the main thread (StrictMode, logged). */
    fun strictModeIfDebuggable(context: Context) {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectCustomSlowCalls().penaltyLog().build())
    }
}
