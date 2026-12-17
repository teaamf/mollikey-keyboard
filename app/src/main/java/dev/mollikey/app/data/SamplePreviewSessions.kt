package dev.mollikey.app.data

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.Asset
import dev.mollikey.core.model.CursorDirection
import dev.mollikey.core.model.EditorActionKind
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.runtime.PlatformPort
import dev.mollikey.core.templates.Templates

/** Preview-only session factory kept in `app.data` to preserve ACT-005 layer isolation. */
internal object SamplePreviewSessions {
    private val previewEditor = object : EditorPort {
        override fun commitText(text: String) = true
        override fun setComposingText(text: String) {}
        override fun finishComposingText() {}
        override fun textBeforeCursor(maxChars: Int) = ""
        override fun hasSelection() = false
        override fun deleteSelection() {}
        override fun deleteBefore(utf16Units: Int) {}
        override fun performAction(action: EditorActionKind) = false
        override fun moveCursor(direction: CursorDirection) = false
        override fun extendSelection(direction: CursorDirection) = false
        override fun selectAll() = false
        override val isMultiLine = false
        override val isSensitive = false
    }

    private val previewPlatform = object : PlatformPort {
        override fun playAudio(asset: Asset) = false
        override fun speak(text: String, languageTag: String?) = false
        override fun commitImage(asset: Asset) = false
        override fun switchToNextInputMethod() = false
        override fun notice(message: String) {}
    }

    fun builtInKeyboard(keyboardId: String? = null): KeyboardSession? {
        val compiled = Compiler.compile(Templates.workspace()) as? CompileResult.Ok ?: return null
        return KeyboardSession(compiled.bundle, keyboardId, previewEditor, previewPlatform)
    }
}
