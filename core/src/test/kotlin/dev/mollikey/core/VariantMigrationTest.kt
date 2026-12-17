package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/**
 * D42: configurations written before D35 (ordered state variants) load, validate and behave as they did. Found on a
 * real phone: a draft saved by an older version (just by visiting the JSON tab) failed VAL-025 after an update, on
 * the built-in Shift key, and the editor refused to open.
 */
class VariantMigrationTest {
    /** The old meaning: the first matching variant, in list order, supplies each field (D6). */
    private fun oldFace(base: Presentation, variants: List<StateVariant>, at: Map<String, String>): Triple<Presentation, Map<Trigger, String>, StyleProperties?> {
        val m = variants.filter { v -> v.conditions.all { at[it.stateId] == it.value } }
        val p = Presentation(
            text = m.firstNotNullOfOrNull { it.presentation?.text } ?: base.text,
            iconAssetId = m.firstNotNullOfOrNull { it.presentation?.iconAssetId } ?: base.iconAssetId,
            imageAssetId = m.firstNotNullOfOrNull { it.presentation?.imageAssetId } ?: base.imageAssetId,
            contentDescription = m.firstNotNullOfOrNull { it.presentation?.contentDescription } ?: base.contentDescription)
        val bindings = Trigger.entries.mapNotNull { t -> m.firstNotNullOfOrNull { v -> v.bindings?.firstOrNull { it.trigger == t }?.effectId }?.let { t to it } }.toMap()
        return Triple(p, bindings, m.firstNotNullOfOrNull { it.styleOverride })
    }
    /** The new meaning (D35): every matching variant, merged field by field (they may not disagree). */
    private fun newFace(base: Presentation, variants: List<StateVariant>, at: Map<String, String>): Triple<Presentation, Map<Trigger, String>, StyleProperties?> {
        val m = variants.filter { v -> v.conditions.all { at[it.stateId] == it.value } }
        var p = base
        m.forEach { p = p.overriddenBy(it.presentation) }
        val bindings = m.flatMap { it.bindings.orEmpty() }.associate { it.trigger to it.effectId }
        return Triple(p, bindings, m.firstNotNullOfOrNull { it.styleOverride })
    }
    private fun assignments(states: List<StateDef>): List<Map<String, String>> =
        states.fold(listOf(emptyMap())) { acc, s -> acc.flatMap { a -> s.values.map { v -> a + (s.id to v) } } }

    /** The real draft an older version saved: it loads with no errors, and every key behaves exactly as before. */
    @Test fun aBuiltInDraftSavedBeforeD35LoadsAndBehavesTheSame() {
        val text = javaClass.getResource("/drafts/builtin-before-d35.json")!!.readText()
        val raw = Codec.json.decodeFromString(Workspace.serializer(), text)
        assertTrue("precondition: the old draft fails today's rule without migration",
            Validator.validate(raw).errors.any { it.rule == "VAL-025" })
        val ok = Codec.decode(text) as Codec.Result.Ok
        assertEquals(listOf<String>(), Validator.validate(ok.workspace).errors.map { "${it.rule} ${it.message}" })
        assertTrue("the author is told what was upgraded: ${ok.notes}", ok.notes.any { "Shift" in it })
        assertTrue(Compiler.compile(ok.workspace) is CompileResult.Ok)
        for (b in raw.buttons) {
            val after = ok.workspace.buttons.single { it.id == b.id }
            val used = raw.states.filter { s -> b.stateVariants.any { v -> v.conditions.any { it.stateId == s.id } } }
            for (at in assignments(used)) assertEquals("${b.id} at $at", oldFace(b.presentation, b.stateVariants, at), newFace(after.presentation, after.stateVariants, at))
        }
    }

    /** Any ordered variant list: afterwards nothing conflicts, and every state combination gives the old face. */
    @Test fun orderedVariantsBecomeOrderFreeWithTheSameMeaning() {
        val states = listOf(StateDef("s", listOf("a", "b", "c"), "a"), StateDef("t", listOf("x", "y"), "x"), StateDef("u", listOf("0", "1"), "0"))
        val rnd = Random(42)
        fun cond() = states.random(rnd).let { StateCondition(it.id, it.values.random(rnd)) }
        fun variant(): StateVariant {
            val c = (1..(1 + rnd.nextInt(2))).map { cond() }.distinctBy { it.stateId }
            return StateVariant(c.first(), andWhen = c.drop(1),
                presentation = Presentation(text = listOf("A", "B", null).random(rnd), contentDescription = listOf("d1", "d2", null).random(rnd)).takeIf { it != Presentation() },
                bindings = listOf(Trigger.TAP, Trigger.LONG_PRESS).filter { rnd.nextBoolean() }.map { Binding(it, "fx-" + rnd.nextInt(3)) }.ifEmpty { null },
                styleOverride = if (rnd.nextInt(3) == 0) StyleProperties(background = listOf("#FF000000", "#FFFFFFFF").random(rnd)) else null)
        }
        val base = Presentation(text = "k")
        repeat(500) { n ->
            val vs = (1..(1 + rnd.nextInt(4))).map { variant() }
            val ws = Workspace(states = states, buttons = listOf(Button("k", presentation = base, stateVariants = vs)))
            val (migrated, _) = VariantMigration.migrate(ws)
            val after = migrated.buttons.single().stateVariants
            val conflicts = Validator.validate(migrated.copy(keyboards = emptyList())).errors.filter { it.rule == "VAL-025" }
            assertTrue("case $n: no conflicts left: $conflicts\n$vs\n$after", conflicts.isEmpty())
            for (at in assignments(states)) assertEquals("case $n at $at\nbefore $vs\nafter $after", oldFace(base, vs, at), newFace(base, after, at))
        }
    }

    @Test fun currentConfigurationsAreUnchanged() {
        val ws = Templates.workspace()
        val (migrated, notes) = VariantMigration.migrate(ws)
        assertEquals(ws, migrated); assertTrue(notes.isEmpty())
    }
}
