package dev.mollikey.app

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.autofill.inline.v1.InlineSuggestionUi

/**
 * Debug-only stand-in for a password manager (D80 test): for any text field it offers one made-up value, "test-user",
 * as an inline chip for the keyboard's bar. Never in release builds.
 */
class TestAutofillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, cancel: CancellationSignal, callback: FillCallback) {
        // Inline chips exist from Android 11; before that this stand-in offers nothing.
        if (android.os.Build.VERSION.SDK_INT < 30) callback.onSuccess(null) else offerChip(request, callback)
    }

    // `.slice` is how an autofill service hands Android its chip content (Android's own autofill samples do the same);
    // the library marks the getter internal. Debug-only test code.
    @android.annotation.SuppressLint("RestrictedApi")
    @RequiresApi(30)
    private fun offerChip(request: FillRequest, callback: FillCallback) {
        val field = request.fillContexts.lastOrNull()?.structure?.let(::firstTextField)
        val spec = request.inlineSuggestionsRequest?.inlinePresentationSpecs?.firstOrNull()
        if (field == null || spec == null) { callback.onSuccess(null); return }
        val attribution = PendingIntent.getService(this, 0, Intent(this, TestAutofillService::class.java), PendingIntent.FLAG_IMMUTABLE)
        val chip = InlinePresentation(InlineSuggestionUi.newContentBuilder(attribution).setTitle(VALUE).build().slice, spec, false)
        val menu = RemoteViews(packageName, android.R.layout.simple_list_item_1).apply { setTextViewText(android.R.id.text1, VALUE) }
        @Suppress("DEPRECATION")   // the API 30 form, so the same service runs on every version the test covers
        val data = Dataset.Builder().setValue(field, AutofillValue.forText(VALUE), menu, chip).build()
        callback.onSuccess(FillResponse.Builder().addDataset(data).build())
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) = callback.onSuccess()

    private fun firstTextField(s: AssistStructure): AutofillId? {
        fun walk(n: AssistStructure.ViewNode): AutofillId? =
            if (n.autofillType == android.view.View.AUTOFILL_TYPE_TEXT && n.isFocused) n.autofillId
            else (0 until n.childCount).firstNotNullOfOrNull { walk(n.getChildAt(it)) }
        return (0 until s.windowNodeCount).firstNotNullOfOrNull { walk(s.getWindowNodeAt(it).rootViewNode) }
    }

    companion object { const val VALUE = "test-user" }
}
