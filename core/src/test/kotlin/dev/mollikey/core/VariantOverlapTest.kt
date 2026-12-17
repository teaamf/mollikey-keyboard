package dev.mollikey.core

import dev.mollikey.core.model.StateCondition
import dev.mollikey.core.model.StateVariant
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/**
 * The overlap relation behind VAL-025 (D35): variants A and B overlap iff, for every state constrained by both, their
 * required values are compatible. `andWhen` is a plain conjunction, so a condition counts the same wherever it sits.
 */
class VariantOverlapTest {
    private fun v(vararg c: Pair<String, String>): StateVariant {
        val conds = c.map { (s, value) -> StateCondition(s, value) }
        return StateVariant(conds.first(), andWhen = conds.drop(1))
    }

    private data class Row(val name: String, val a: StateVariant, val b: StateVariant, val overlap: Boolean)

    private val table = listOf(
        Row("same single condition", v("s" to "x"), v("s" to "x"), true),
        Row("same state, different values", v("s" to "x"), v("s" to "y"), false),
        Row("different states only", v("s" to "x"), v("t" to "y"), true),
        Row("subset of conditions", v("s" to "x"), v("s" to "x", "t" to "y"), true),
        Row("shared state agrees, extra states differ", v("s" to "x", "t" to "y"), v("s" to "x", "u" to "z"), true),
        Row("one shared state of two differs", v("s" to "x", "t" to "y"), v("s" to "x", "t" to "z"), false),
        Row("partly shared, compatible", v("s" to "x", "t" to "y"), v("t" to "y", "u" to "w"), true),
        Row("conflict found in andWhen, not the first condition", v("s" to "x"), v("t" to "y", "s" to "z"), false),
        Row("conflict between both andWhen lists", v("u" to "1", "s" to "x"), v("t" to "2", "s" to "y"), false),
        Row("built-in Shift: upper while caps off vs caps on", v("case" to "upper", "caps-lock" to "off"), v("caps-lock" to "on"), false),
        Row("built-in Shift: upper while caps off vs case upper", v("case" to "upper", "caps-lock" to "off"), v("case" to "upper"), true),
    )

    @Test fun overlapTable() {
        for (r in table) {
            assertEquals("${r.name} (A,B)", r.overlap, r.a.overlaps(r.b))
            assertEquals("${r.name} (B,A): the relation is symmetric", r.overlap, r.b.overlaps(r.a))
        }
        table.forEach { assertTrue("${it.name}: a variant overlaps itself", it.a.overlaps(it.a)) }
    }

    /** The relation matches its meaning: some assignment of state values satisfies both variants. */
    @Test fun overlapMeansSomeRuntimeStateSatisfiesBoth() {
        val states = listOf("s", "t", "u"); val values = listOf("x", "y", "z")
        val assignments = values.flatMap { a -> values.flatMap { b -> values.map { c -> mapOf("s" to a, "t" to b, "u" to c) } } }
        fun holds(v: StateVariant, at: Map<String, String>) = v.conditions.all { at[it.stateId] == it.value }
        val rnd = Random(35)
        fun random(): StateVariant {
            val picked = states.shuffled(rnd).take(1 + rnd.nextInt(states.size))   // each state at most once (VAL-008)
            return v(*picked.map { it to values.random(rnd) }.toTypedArray())
        }
        repeat(2000) {
            val a = random(); val b = random()
            assertEquals("$a / $b", assignments.any { holds(a, it) && holds(b, it) }, a.overlaps(b))
        }
    }

    /** Negative control: the table rejects a relation that ignores `andWhen` (the pre-D35 single-condition check). */
    @Test fun tableCatchesARelationThatIgnoresAndWhen() {
        fun firstConditionOnly(a: StateVariant, b: StateVariant) = a.condition.stateId != b.condition.stateId || a.condition.value == b.condition.value
        val wrong = table.filter { firstConditionOnly(it.a, it.b) != it.overlap }.map { it.name }
        assertEquals(listOf("one shared state of two differs", "conflict found in andWhen, not the first condition",
            "conflict between both andWhen lists", "built-in Shift: upper while caps off vs caps on"), wrong)
    }
}
