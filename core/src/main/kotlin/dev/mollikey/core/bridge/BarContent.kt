package dev.mollikey.core.bridge

import dev.mollikey.core.compile.CompiledKey
import dev.mollikey.core.model.BarMoment

/**
 * D72 (owner, 24 October): the bar above the keys follows the moment instead of showing every tool at once. Pinned
 * keys (no moments declared, e.g. More) always show, in their place; the others show only when one of their moments
 * holds, at most [MAX_CONTEXT] of them, in the toolbar's own order so a key is always found in the same relative
 * place. A steady bar shows every key all the time (nothing appears or disappears under the finger).
 */
object BarContent {
    const val MAX_CONTEXT = 3

    fun visible(tools: List<CompiledKey>, moments: Set<BarMoment>, steady: Boolean): List<CompiledKey> {
        val ordered = tools.sortedWith(compareBy({ it.row }, { it.column }))
        if (steady) return ordered
        var context = 0
        return ordered.filter { k ->
            val w = k.barWhen ?: return@filter true
            (w.any { it in moments } && context < MAX_CONTEXT).also { if (it) context++ }
        }
    }
}
