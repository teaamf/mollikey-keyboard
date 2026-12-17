package dev.mollikey.app

import android.service.textservice.SpellCheckerService
import android.os.Build
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo

/**
 * Debug-only spell checker with fixed answers, so the Android spell-checker Bridge can be tested end to end through
 * the real TextServicesManager brokering (D48), on any emulator. Not in release builds.
 * "teh" → the, ten; "wrod" → word; "nochips" → a typo whose list must not be shown; "unsure" → suggestions without
 * calling it a typo; a word starting with "slow" answers after [SLOW_MS], with "hang" after [HANG_MS] (a stalled
 * service); every other word is known.
 */
class TestSpellCheckerService : SpellCheckerService() {
    override fun createSession(): Session = object : Session() {
        override fun onCreate() {}
        override fun onGetSuggestions(textInfo: TextInfo, suggestionsLimit: Int): SuggestionsInfo {
            val word = textInfo.text
            if (word.startsWith("slow")) Thread.sleep(SLOW_MS)
            if (word.startsWith("hang")) Thread.sleep(HANG_MS)
            val typo = SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO or SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS
            val (attrs, fixes) = when (word.removePrefix("slow").removePrefix("hang")) {
                "teh" -> typo to arrayOf("the", "ten")
                "wrod" -> typo to arrayOf("word")
                // Older Android has no don't-show flag: report no typo there, so it still shows no list.
                "nochips" -> (if (Build.VERSION.SDK_INT >= 31) typo or SuggestionsInfo.RESULT_ATTR_DONT_SHOW_UI_FOR_SUGGESTIONS else 0) to arrayOf("no chips")
                "unsure" -> 0 to arrayOf("sure")
                else -> SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY to emptyArray()
            }
            return SuggestionsInfo(attrs, fixes.take(suggestionsLimit).toTypedArray(), textInfo.cookie, textInfo.sequence)
        }
    }

    companion object { const val SLOW_MS = 1500L; const val HANG_MS = 9000L }
}
