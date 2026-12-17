package dev.mollikey.app

import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * Plain host editors: tests read their real text, independent of anything the IME reports.
 * [editor] (multi-line), [password] (single-line, sensitive), [second] (another plain field, for field switching) and
 * [composeText] (a Compose text field, a different editor implementation).
 */
class TestHostActivity : ComponentActivity() {
    lateinit var editor: EditText
    lateinit var password: EditText
    lateinit var second: EditText
    /** A host that refuses clipboard operations (stands in for apps that don't support them). */
    lateinit var locked: EditText
    /** A field that accepts pictures and recordings from the keyboard (as chat apps do for pictures); records what arrived. */
    lateinit var media: EditText
    val mediaReceived = mutableListOf<String>()
    val composeText = TextFieldState()
    val composeFocus = FocusRequester()
    lateinit var composeView: ComposeView
    var actionsPerformed = 0
    var committedCompletion: android.view.inputmethod.CompletionInfo? = null
    private var imeAnimations = 0

    /**
     * Main thread. The IME is fully shown: the window's raw insets give the IME a real height (the current, animated
     * value, which stays 0 until the show is applied; `isVisible` alone flips as soon as the show is requested, before
     * the keyboard is on screen) and no IME animation is running. Raw insets, because adjustResize consumes them before
     * they reach the content view.
     */
    fun imeSettled(): Boolean = if (Build.VERSION.SDK_INT >= 30) {
        val raw = window.decorView.rootWindowInsets
        imeAnimations == 0 && raw != null && raw.isVisible(WindowInsets.Type.ime()) && raw.getInsets(WindowInsets.Type.ime()).bottom > 0
    } else true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        editor = object : EditText(this) {
            override fun onCommitCompletion(completion: android.view.inputmethod.CompletionInfo) {
                committedCompletion = completion
                setText(completion.text); setSelection(text.length)
            }
        }.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            contentDescription = "host editor"
        }
        password = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ -> actionsPerformed++; true }
        }
        second = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            contentDescription = "second editor"
        }
        locked = object : EditText(this) {
            override fun onTextContextMenuItem(id: Int): Boolean =
                if (id == android.R.id.cut || id == android.R.id.copy || id == android.R.id.paste || id == android.R.id.pasteAsPlainText) false
                else super.onTextContextMenuItem(id)
        }.apply { inputType = InputType.TYPE_CLASS_TEXT; contentDescription = "locked editor" }
        media = object : EditText(this) {
            override fun onCreateInputConnection(outAttrs: EditorInfo): android.view.inputmethod.InputConnection? {
                val ic = super.onCreateInputConnection(outAttrs) ?: return null
                androidx.core.view.inputmethod.EditorInfoCompat.setContentMimeTypes(outAttrs, arrayOf("image/*", "audio/*"))
                return androidx.core.view.inputmethod.InputConnectionCompat.createWrapper(this, ic, outAttrs)
            }
        }.apply {
            inputType = InputType.TYPE_CLASS_TEXT; contentDescription = "media editor"
            androidx.core.view.ViewCompat.setOnReceiveContentListener(this, arrayOf("image/*", "audio/*")) { _, content ->
                mediaReceived += content.clip.description.getMimeType(0)
                null // Consume the content, as the previous commit-content listener did.
            }
        }
        composeView = ComposeView(this).apply {
            setContent {
                BasicTextField(composeText, Modifier.fillMaxWidth().padding(8.dp).border(1.dp, Color.Gray).padding(8.dp).testTag("compose field").focusRequester(composeFocus))
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(editor); addView(password); addView(second); addView(locked); addView(media); addView(composeView)
        }
        // Edge-to-edge is enforced from target SDK 35: keep the editors clear of the system bars.
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(bars.left, bars.top, bars.right, 0)
            }
            insets
        }
        // Readiness for tests: whether the IME is on screen and its show/hide animation has finished.
        if (Build.VERSION.SDK_INT >= 30) root.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onPrepare(animation: WindowInsetsAnimation) { if (animation.typeMask and WindowInsets.Type.ime() != 0) imeAnimations++ }
            override fun onProgress(insets: WindowInsets, running: MutableList<WindowInsetsAnimation>) = insets
            override fun onEnd(animation: WindowInsetsAnimation) { if (animation.typeMask and WindowInsets.Type.ime() != 0) imeAnimations-- }
        })
        setContentView(root)
        editor.requestFocus()
    }

    private var shownOnce = false
    private var requestedFocus: View? = null

    /** Ask for the keyboard once the window has focus; earlier requests are dropped on newer Android versions. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || shownOnce) return
        shownOnce = true
        val target = requestedFocus ?: window?.currentFocus ?: editor
        if (!target.hasFocus()) {
            if (target === composeView) runCatching { composeFocus.requestFocus() }
            if (!target.hasFocus()) target.requestFocus()
        }
        // Posted so the target is the served view; both paths are used because versions differ in which one they honour.
        target.post {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(target, 0)
            if (Build.VERSION.SDK_INT >= 30) target.windowInsetsController?.show(WindowInsets.Type.ime())
        }
    }

    fun hasWindowFocusNow(): Boolean = hasWindowFocus()

    /** Move input focus to the Compose field and show the keyboard for it. */
    fun focusCompose() {
        requestedFocus = composeView
        composeFocus.requestFocus()
        composeView.post {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(composeView, 0)
            if (Build.VERSION.SDK_INT >= 30) composeView.windowInsetsController?.show(WindowInsets.Type.ime())
        }
    }

    /** Move input focus to [view] and keep the keyboard shown, as a user tapping another field would. */
    fun focus(view: View) {
        requestedFocus = view
        view.requestFocus()
        view.post {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(view, 0)
            if (Build.VERSION.SDK_INT >= 30) view.windowInsetsController?.show(WindowInsets.Type.ime())
        }
    }
}
