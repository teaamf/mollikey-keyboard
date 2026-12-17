package dev.mollikey.app.e2e

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import android.view.inputmethod.InputMethodManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityViewCheckResult
import com.google.android.apps.common.testing.accessibility.framework.checks.TouchTargetSizeCheck
import org.hamcrest.Description
import org.hamcrest.TypeSafeMatcher
import org.junit.Assert.fail
import java.io.File

/**
 * Pure opaque-box instrumentation helpers for [dev.mollikey.app.OpaqueBoxE2ECoverageTest].
 * Strictly avoids any reference to `dev.mollikey.core.*`, `Repository`, `MolliKeyImeService`,
 * `KeyboardView`, or internal test hooks; interacts solely through Compose semantics,
 * Android Accessibility (`TYPE_INPUT_METHOD`), injected `MotionEvent`s, screenshots, shell,
 * and host Android views.
 */
internal object OpaqueBoxHarness {
    const val IME_ID = "dev.mollikey.app/.ime.MolliKeyImeService"

    fun inst(): Instrumentation = InstrumentationRegistry.getInstrumentation()
    fun ui(): UiAutomation = inst().uiAutomation
    fun ctx(): Context = inst().targetContext

    fun isPreserveDevice(): Boolean {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("preserveDevice") == "true") return true
        if (args.getString("allowBackedUpDraftReset") == "true") return false
        return args.getString("preserveDeviceClipboard") == "true"
    }

    fun deleteDraftIfDisposable() {
        check(!isPreserveDevice()) { "Refusing to mutate device draft under preserveDevice=true" }
        val root = File(ctx().filesDir, "mollikey")
        File(root, "workspace.json").delete()
        File(root, "ACTIVE").delete()
        File(root, "generations").apply {
            deleteRecursively()
            mkdirs()
        }
        File(root, "words").deleteRecursively()
        File(root, "assets").deleteRecursively()
        File(ctx().noBackupFilesDir, "json-editor-scratch.json").delete()
        ctx().deleteSharedPreferences("runtime")
    }

    fun keyboardShapedKeyMatcher(density: Float) = object : TypeSafeMatcher<AccessibilityViewCheckResult>() {
        override fun describeTo(d: Description) {
            d.appendText("a keyboard-shaped target: 48 dp tall, at least 24 dp wide")
        }

        override fun matchesSafely(r: AccessibilityViewCheckResult): Boolean {
            if (r.accessibilityHierarchyCheck != TouchTargetSizeCheck::class.java) return false
            val b = r.element?.boundsInScreen ?: return false
            return b.height / density >= 47.5f && b.width / density >= 24f
        }
    }

    fun runShell(command: String): String {
        val pfd: ParcelFileDescriptor = ui().executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    fun ensureMolliKeySelected() {
        runShell("ime enable $IME_ID")
        SystemClock.sleep(300)
        runShell("ime set $IME_ID")
        runShell("settings put secure show_ime_with_hard_keyboard 1")
        val end = SystemClock.uptimeMillis() + 10_000
        var stable = 0
        while (SystemClock.uptimeMillis() < end) {
            val cur = Settings.Secure.getString(ctx().contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            if (cur == IME_ID) {
                stable++
                if (stable >= 2) return
            } else {
                stable = 0
                runShell("ime set $IME_ID")
            }
            SystemClock.sleep(250)
        }
        val actual = Settings.Secure.getString(ctx().contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        if (actual != IME_ID) fail("Expected DEFAULT_INPUT_METHOD=$IME_ID but was $actual")
    }

    fun see(compose: ComposeTestRule, text: String, substring: Boolean = true, inDialog: Boolean = false, timeoutMs: Long = 35_000) {
        val matcher = hasText(text, substring = substring).let {
            if (inDialog) it and hasAnyAncestor(isDialog()) else it
        }
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            val nodes = runCatching { compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes() }.getOrElse { emptyList() }
            if (nodes.isNotEmpty()) return
            SystemClock.sleep(120)
        }
        val tree = runCatching { compose.onRoot(useUnmergedTree = false).printToString() }.getOrDefault("")
        fail("Timed out waiting for Compose text '$text' (inDialog=$inDialog)\n$tree")
    }

    fun seeDesc(compose: ComposeTestRule, desc: String, substring: Boolean = true, timeoutMs: Long = 20_000) {
        val matcher = SemanticsMatcher("desc '$desc'") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                .any { if (substring) it.contains(desc, ignoreCase = false) else it == desc }
        }
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            val found = runCatching { compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
            if (found) return
            SystemClock.sleep(120)
        }
        val visibleDescs = runCatching {
            compose.onAllNodes(
                SemanticsMatcher("any desc") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.isNotEmpty() == true },
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
                .distinct()
        }.getOrDefault(emptyList())
        fail("Timed out waiting for semantics contentDescription '$desc'; visible=$visibleDescs")
    }

    fun scrollToText(compose: ComposeTestRule, text: String, substring: Boolean = false, inDialog: Boolean = false) {
        val target = hasText(text, substring = substring).let {
            if (inDialog) it and hasAnyAncestor(isDialog()) else it and !hasAnyAncestor(isDialog())
        }
        val match = compose.onAllNodes(target, useUnmergedTree = false).fetchSemanticsNodes()
        if (match.isNotEmpty()) {
            runCatching { compose.onAllNodes(target).onFirst().performScrollTo() }
            return
        }
        val scroller = hasScrollToNodeAction().let {
            if (inDialog) it and hasAnyAncestor(isDialog()) else it and !hasAnyAncestor(isDialog())
        }
        if (compose.onAllNodes(scroller).fetchSemanticsNodes().isNotEmpty()) {
            runCatching { compose.onAllNodes(scroller).onFirst().performScrollToNode(target) }
        }
    }

    private fun ensureInScrollViewport(compose: ComposeTestRule, target: SemanticsNodeInteraction, inDialog: Boolean) {
        runCatching { target.performScrollTo() }
        val node = runCatching { target.fetchSemanticsNode() }.getOrNull() ?: return
        val scrollerMatcher = if (inDialog) hasScrollAction() and hasAnyAncestor(isDialog()) else hasScrollAction() and !hasAnyAncestor(isDialog())
        val scrollers = compose.onAllNodes(scrollerMatcher).fetchSemanticsNodes()
        val scroller = scrollers.firstOrNull { s ->
            val a = s.boundsInRoot
            val b = node.boundsInRoot
            b.center.x >= a.left && b.center.x <= a.right
        } ?: return
        val sBounds = scroller.boundsInRoot
        val tBounds = node.boundsInRoot
        val dy = when {
            tBounds.bottom > sBounds.bottom - 8f -> tBounds.bottom - sBounds.bottom + 24f
            tBounds.top < sBounds.top + 8f -> tBounds.top - sBounds.top - 24f
            else -> 0f
        }
        if (dy != 0f) {
            runCatching {
                compose.onAllNodes(scrollerMatcher).onFirst()
                    .performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, dy) }
                compose.waitForIdle()
            }
        }
    }

    fun click(compose: ComposeTestRule, text: String, substring: Boolean = false, inDialog: Boolean = false, timeoutMs: Long = 25_000) {
        val textMatch = hasText(text, substring = substring) or hasAnyDescendant(hasText(text, substring = substring))
        val matcher = (textMatch and hasClickAction() and isEnabled()).let {
            if (inDialog) it and hasAnyAncestor(isDialog()) else it and !hasAnyAncestor(isDialog())
        }
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            val nodes = runCatching { compose.onAllNodes(matcher).fetchSemanticsNodes() }.getOrElse { emptyList() }
            if (nodes.isNotEmpty()) {
                val target = compose.onAllNodes(matcher).onFirst()
                ensureInScrollViewport(compose, target, inDialog)
                try {
                    target.performClick()
                } catch (t: Throwable) {
                    val tree = runCatching { compose.onRoot(useUnmergedTree = false).printToString() }.getOrDefault("")
                    throw AssertionError("Failed clicking '$text': ${t.message}\n$tree", t)
                }
                compose.waitForIdle()
                return
            }
            SystemClock.sleep(150)
        }
        val tree = runCatching { compose.onRoot(useUnmergedTree = false).printToString() }.getOrDefault("")
        fail("Timed out clicking Compose node '$text' (inDialog=$inDialog)\n$tree")
    }

    fun clickDesc(compose: ComposeTestRule, desc: String, substring: Boolean = false, inDialog: Boolean = false, timeoutMs: Long = 20_000) {
        val matcher = (SemanticsMatcher("desc '$desc' clickable") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                .any { if (substring) it.contains(desc) else it == desc }
        } and hasClickAction() and isEnabled()).let {
            if (inDialog) it and hasAnyAncestor(isDialog()) else it and !hasAnyAncestor(isDialog())
        }
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (runCatching { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)) {
                val target = compose.onAllNodes(matcher).onFirst()
                ensureInScrollViewport(compose, target, inDialog)
                try {
                    target.performClick()
                } catch (t: Throwable) {
                    val tree = runCatching { compose.onRoot(useUnmergedTree = false).printToString() }.getOrDefault("")
                    throw AssertionError("Failed clicking desc '$desc': ${t.message}\n$tree", t)
                }
                compose.waitForIdle()
                return
            }
            SystemClock.sleep(120)
        }
        val tree = runCatching { compose.onRoot(useUnmergedTree = false).printToString() }.getOrDefault("")
        fail("Timed out clicking contentDescription '$desc'\n$tree")
    }

    private fun hideSoftKeyboardWithoutBack() {
        inst().runOnMainSync {
            val imm = ctx().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach { act ->
                act.window?.decorView?.windowToken?.let { token ->
                    imm.hideSoftInputFromWindow(token, 0)
                }
            }
        }
    }

    fun replaceLabeledField(compose: ComposeTestRule, label: String, value: String, inDialog: Boolean = false) {
        val matcher = (hasSetTextAction() and hasText(label, substring = true)).let {
            if (inDialog) it and hasAnyAncestor(isDialog()) else it and !hasAnyAncestor(isDialog())
        }
        val end = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < end) {
            if (runCatching { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)) {
                compose.onAllNodes(matcher).onFirst().performTextReplacement(value)
                compose.waitForIdle()
                hideSoftKeyboardWithoutBack()
                compose.waitForIdle()
                return
            }
            SystemClock.sleep(120)
        }
        val tree = runCatching { compose.onRoot(useUnmergedTree = false).printToString() }.getOrDefault("")
        fail("Timed out finding editable field '$label' (inDialog=$inDialog)\n$tree")
    }

    fun enableInteractiveWindows() {
        val u = ui()
        val info = u.serviceInfo ?: return
        if ((info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS) == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            u.serviceInfo = info
        }
    }

    fun findImeWindow(): AccessibilityWindowInfo? {
        enableInteractiveWindows()
        return ui().windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.root != null }
    }

    fun collectImeNodes(root: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        out += root
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let { collectImeNodes(it, out) }
        }
    }

    fun findImeNode(predicate: (AccessibilityNodeInfo) -> Boolean, timeoutMs: Long = 10_000): AccessibilityNodeInfo {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            val root = findImeWindow()?.root
            if (root != null) {
                val all = ArrayList<AccessibilityNodeInfo>()
                collectImeNodes(root, all)
                val hit = all.firstOrNull(predicate)
                if (hit != null) return hit
            }
            SystemClock.sleep(80)
        }
        val available = findImeWindow()?.root?.let { r ->
            ArrayList<AccessibilityNodeInfo>().also { collectImeNodes(r, it) }
                .mapNotNull { it.contentDescription?.toString()?.takeIf(String::isNotBlank) }
                .distinct()
        }.orEmpty()
        fail("IME node not found within ${timeoutMs}ms; visible descriptions=$available")
        error("unreachable")
    }

    fun findImeKeyByLabel(label: String, ignoreCase: Boolean = false, timeoutMs: Long = 10_000): AccessibilityNodeInfo =
        findImeNode({ n -> n.contentDescription?.toString()?.equals(label, ignoreCase = ignoreCase) == true }, timeoutMs)

    fun waitImeGoneOrChanged(timeoutMs: Long = 6_000, predicate: (List<AccessibilityNodeInfo>) -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            val all = findImeWindow()?.root?.let { r ->
                ArrayList<AccessibilityNodeInfo>().also { collectImeNodes(r, it) }
            }.orEmpty()
            if (predicate(all)) return
            SystemClock.sleep(80)
        }
        fail("IME window predicate timed out after ${timeoutMs}ms")
    }

    fun waitImeSettled(timeoutMs: Long = 10_000) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        var lastSignature: String? = null
        var stable = 0
        while (SystemClock.uptimeMillis() < end) {
            val win = findImeWindow()
            val root = win?.root
            if (win != null && root != null) {
                val winRect = Rect().also { win.getBoundsInScreen(it) }
                val all = ArrayList<AccessibilityNodeInfo>()
                collectImeNodes(root, all)
                val sig = buildString {
                    append(winRect.flattenToString())
                    all.asSequence()
                        .filter { !it.contentDescription.isNullOrBlank() }
                        .forEach { n ->
                            append('|').append(n.contentDescription)
                                .append('@').append(imeBounds(n).flattenToString())
                                .append('@').append(n.isEnabled)
                                .append('@').append(n.isSelected)
                        }
                }
                if (all.any { !it.contentDescription.isNullOrBlank() } && sig == lastSignature) {
                    stable++
                    if (stable >= 8) return
                } else {
                    lastSignature = sig
                    stable = 0
                }
            } else {
                lastSignature = null
                stable = 0
            }
            SystemClock.sleep(100)
        }
        fail("IME window bounds did not stabilize within ${timeoutMs}ms (D36)")
    }

    fun imeBounds(node: AccessibilityNodeInfo): Rect = Rect().also { node.getBoundsInScreen(it) }

    fun injectTap(x: Float, y: Float) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        ui().injectInputEvent(down, true)
        down.recycle()
        SystemClock.sleep(30)
        val upTime = SystemClock.uptimeMillis()
        val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        ui().injectInputEvent(up, true)
        up.recycle()
        inst().waitForIdleSync()
        SystemClock.sleep(60)
    }

    fun injectHold(x: Float, y: Float, holdMs: Long) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        ui().injectInputEvent(down, true)
        down.recycle()
        SystemClock.sleep(holdMs)
        val upTime = SystemClock.uptimeMillis()
        val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        ui().injectInputEvent(up, true)
        up.recycle()
        inst().waitForIdleSync()
        SystemClock.sleep(90)
    }

    fun injectDrag(startX: Float, startY: Float, endX: Float, endY: Float, steps: Int = 8, stepPauseMs: Long = 20) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        ui().injectInputEvent(down, true)
        down.recycle()
        for (i in 1..steps) {
            SystemClock.sleep(stepPauseMs)
            val t = i.toFloat() / steps
            val x = startX + (endX - startX) * t
            val y = startY + (endY - startY) * t
            val move = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            ui().injectInputEvent(move, true)
            move.recycle()
        }
        SystemClock.sleep(30)
        val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, endX, endY, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        ui().injectInputEvent(up, true)
        up.recycle()
        inst().waitForIdleSync()
        SystemClock.sleep(90)
    }

    fun eventually(timeoutMs: Long = 5_000L, intervalMs: Long = 50L, block: () -> Unit) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            try {
                block()
                return
            } catch (e: AssertionError) {
                if (SystemClock.uptimeMillis() >= end) throw e
                SystemClock.sleep(intervalMs)
            }
        }
    }

    fun tapImeKey(label: String, ignoreCase: Boolean = false) {
        val r = imeBounds(findImeKeyByLabel(label, ignoreCase))
        injectTap(r.exactCenterX(), r.exactCenterY())
    }

    fun holdImeKey(label: String, holdMs: Long, ignoreCase: Boolean = false) {
        val r = imeBounds(findImeKeyByLabel(label, ignoreCase))
        injectHold(r.exactCenterX(), r.exactCenterY(), holdMs)
    }

    fun dragImeKey(label: String, dxDp: Float, dyDp: Float = 0f, steps: Int = 10) {
        val r = imeBounds(findImeKeyByLabel(label))
        val density = ctx().resources.displayMetrics.density
        injectDrag(r.exactCenterX(), r.exactCenterY(), r.exactCenterX() + dxDp * density, r.exactCenterY() + dyDp * density, steps)
    }

    fun takeScreen(): Bitmap {
        repeat(10) {
            ui().takeScreenshot()?.let { return it }
            SystemClock.sleep(300)
        }
        val pfd = ui().executeShellCommand("screencap -p")
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            BitmapFactory.decodeStream(input)
        } ?: error("Failed to capture device screenshot via UiAutomation or screencap")
    }

    fun declaredPermissions(): Set<String> {
        val info: PackageInfo = if (Build.VERSION.SDK_INT >= 33) {
            ctx().packageManager.getPackageInfo(
                ctx().packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            ctx().packageManager.getPackageInfo(ctx().packageName, PackageManager.GET_PERMISSIONS)
        }
        return info.requestedPermissions?.toSet().orEmpty()
    }
}
