package dev.mollikey.app.ime

import android.view.inputmethod.EditorInfo
import dev.mollikey.core.model.EditorActionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorActionTest {
    @Test fun explicitSendNeedsAnAdvertisedSendAction() {
        assertEquals(EditorInfo.IME_ACTION_SEND, androidEditorAction(EditorActionKind.SEND,
            EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION, multiline = true))
        for (other in listOf(EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_UNSPECIFIED)) {
            assertNull(androidEditorAction(EditorActionKind.SEND, other, multiline = false))
        }
    }

    @Test fun contextualEnterRespectsTheEditorsInlineActionPolicy() {
        assertEquals(EditorInfo.IME_ACTION_SEND, androidEditorAction(EditorActionKind.ENTER,
            EditorInfo.IME_ACTION_SEND, multiline = false))
        assertNull(androidEditorAction(EditorActionKind.ENTER, EditorInfo.IME_ACTION_SEND, multiline = true))
        assertNull(androidEditorAction(EditorActionKind.ENTER,
            EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION, multiline = false))
    }
}
