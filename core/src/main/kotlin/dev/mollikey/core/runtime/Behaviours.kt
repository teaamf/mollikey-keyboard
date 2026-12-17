package dev.mollikey.core.runtime

import dev.mollikey.core.model.StateDef

/**
 * D81 behaviour boxes: each automatic behaviour that shapes typing lives in its own box, with a name, its own setting,
 * and one decision made from a shared reading of the moment. A box decides and the session applies it; the person
 * always wins. Which boxes are on is settled once per bundle, so a box that is off costs nothing per key press.
 */
interface Behaviour {
    val id: String
    /** How the person knows it: the name of its setting. */
    val name: String
    /** The state values this box wants at this moment (empty: nothing to do). Never edits text itself. */
    fun decide(moment: Moment): Map<String, String>
}

/**
 * One reading of the moment, shared by every box: the field is asked for its text once per key press, never once per
 * box (asking the host app crosses processes, the real cost on a phone). Only a few characters, never kept.
 */
class Moment(
    readTextBefore: () -> String,
    val wantsSentenceCaps: Boolean,
    val sensitive: Boolean,
    val composing: Boolean,
    val states: Map<String, String>,
    val stateIds: List<String>,
    val defs: Map<String, StateDef>,
    readHostCaps: () -> Boolean? = { null },
) {
    // Eligibility is decided before any host IPC. All eligible boxes still share one reading.
    val textBefore: String by lazy(LazyThreadSafetyMode.NONE, readTextBefore)
    val hostCaps: Boolean? by lazy(LazyThreadSafetyMode.NONE, readHostCaps)
    companion object {
        /** Enough for every box today: sentence capitals looks at the last few characters. */
        const val CHARS = 4
    }
}

/**
 * What a box did, counted in memory for this keyboard session: never text. *Overridden* means the person undid the
 * box's change straight away (for capitals: turned the capital back off before typing), its regret signal.
 */
data class BehaviourCount(val acted: Int = 0, val overridden: Int = 0)

/** An opaque, session-local opportunity to reverse a pending state change; never a host text-history entry. */
class BehaviourRecovery internal constructor(val id: String, val name: String)

/** Text-free explanation for the current keyboard session. The recovery expires when automatic ownership changes. */
data class BehaviourStatus(val id: String, val name: String, val count: BehaviourCount, val recovery: BehaviourRecovery?)

/**
 * D67 as the first box: where a sentence starts (an empty field, or after ". ", "! ", "? " or a new line), states that
 * declare a sentence-start value take it, if they are at their resting value. Only in fields that ask for sentence
 * capitals; never in a sensitive field or while composing.
 */
object SentenceCapitals : Behaviour {
    override val id = "sentence-capitals"
    override val name = "Capitals at sentence start"

    override fun decide(moment: Moment): Map<String, String> {
        if (!moment.wantsSentenceCaps || moment.sensitive || moment.composing) return emptyMap()
        val start = moment.hostCaps ?: moment.textBefore.let { before -> before.isEmpty() || before.endsWith("\n") ||
            (before.length >= 2 && before.last().isWhitespace() && before.trimEnd().lastOrNull() in setOf('.', '!', '?')) }
        if (!start) return emptyMap()
        return moment.stateIds.mapNotNull { id ->
            val def = moment.defs[id] ?: return@mapNotNull null
            val target = def.sentenceStartValue ?: return@mapNotNull null
            if (moment.states[id] == (def.resetValue ?: def.initial) && target in def.values) id to target else null
        }.toMap()
    }
}
