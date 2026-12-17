package dev.mollikey.core

import dev.mollikey.core.model.*
import dev.mollikey.core.validation.Severity
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Test

/** One minimal violation per SPEC §7 rule, plus the passing baseline. Written from the spec, not the code. */
class ValidationTest {
    private val ok = Fixtures.minimal()
    private fun rules(ws: Workspace) = Validator.validate(ws).rules()
    private fun errors(ws: Workspace) = Validator.validate(ws).errors.map { it.rule }.toSet()
    private fun Workspace.btn(id: String, f: (Button) -> Button) = copy(buttons = buttons.map { if (it.id == id) f(it) else it })

    @Test fun minimalIsValid() {
        val r = Validator.validate(ok)
        assertTrue(r.issues.joinToString("\n"), r.issues.isEmpty())
    }

    @Test fun builtInTemplatesHaveNoErrorsOrWarnings() {
        val r = Validator.validate(Fixtures.builtIn)
        assertTrue(r.issues.joinToString("\n"), r.issues.none { it.severity != Severity.SUGGESTION })
    }

    @Test fun val001BadIdAndDuplicateId() {
        assertTrue("VAL-001" in errors(ok.copy(layouts = ok.layouts + Layout("Bad Id", 1, 1))))
        assertTrue("VAL-001" in errors(ok.copy(layouts = ok.layouts + Layout("l", 1, 1))))
    }

    @Test fun val002MissingReference() {
        assertTrue("VAL-002" in errors(ok.btn("a") { it.copy(bindings = listOf(Binding(Trigger.TAP, "nope"))) }))
        assertTrue("VAL-002" in errors(ok.copy(groups = ok.groups.map { it.copy(layoutId = "missing") })))
        val danglingSwitch = ok.copy(effects = ok.effects + Effect.SetKeyboard("switch-missing", "no-such-kb"))
        assertTrue("VAL-002" in errors(danglingSwitch))
    }

    @Test fun val003EmptyOrRepeatedGroups() {
        assertTrue("VAL-003" in errors(ok.copy(keyboards = listOf(ok.keyboards[0].copy(groupIds = emptyList())))))
        assertTrue("VAL-003" in errors(ok.copy(keyboards = listOf(ok.keyboards[0].copy(groupIds = listOf("g", "g"))))))
    }

    @Test fun val004EmptyGroup() = assertTrue("VAL-004" in errors(ok.copy(groups = ok.groups.map { it.copy(placements = emptyList()) })))

    @Test fun val005OutOfBounds() =
        assertTrue("VAL-005" in errors(ok.copy(groups = ok.groups.map { it.copy(placements = it.placements + Placement("a", 0, 2, columnSpan = 2)) })))

    @Test fun val006Overlap() =
        assertTrue("VAL-006" in errors(ok.copy(groups = ok.groups.map { it.copy(placements = it.placements + Placement("del", 0, 0)) })))

    @Test fun sameButtonTwiceIsAllowed() {
        val ws = ok.copy(layouts = listOf(Layout("l", 1, 4)), groups = ok.groups.map { it.copy(placements = it.placements + Placement("a", 0, 3)) })
        assertTrue(Validator.validate(ws).errors.toString(), Validator.validate(ws).errors.isEmpty())
    }

    @Test fun val007BadStateDefinition() {
        assertTrue("VAL-007" in errors(ok.copy(states = listOf(StateDef("case", listOf("lower"), "lower")))))
        assertTrue("VAL-007" in errors(ok.copy(states = listOf(StateDef("case", listOf("lower", "upper"), "middle")))))
    }

    @Test fun val008UnknownValueOrUndeclaredState() {
        assertTrue("VAL-008" in errors(ok.copy(effects = ok.effects.map { if (it.id == "set-upper") Effect.SetState("set-upper", "case", "UPPER") else it })))
        assertTrue("VAL-008" in errors(ok.copy(keyboards = listOf(ok.keyboards[0].copy(stateIds = emptyList())))))
    }

    @Test fun val009DuplicateTrigger() =
        assertTrue("VAL-009" in errors(ok.btn("a") { it.copy(bindings = it.bindings + Binding(Trigger.TAP, "delete")) }))

    @Test fun val010VariantRules() {
        val v = GroupVariant("v", baseGroupId = "g", overrides = listOf(VariantOverride("not-placed", replaceWithButtonId = "a")))
        assertTrue("VAL-010" in errors(ok.copy(groupVariants = listOf(v))))
        val chained = listOf(GroupVariant("v1", baseGroupId = "g", overrides = listOf(VariantOverride("a", replaceWithButtonId = "del"))),
            GroupVariant("v2", baseGroupId = "v1", overrides = listOf(VariantOverride("a", replaceWithButtonId = "del"))))
        assertTrue("VAL-010" in errors(ok.copy(groupVariants = chained)))
    }

    @Test fun variantReplacementAndBindingOverrideCombine() {
        val ws = ok.copy(
            buttons = ok.buttons + Button("a2", presentation = Presentation("α"), bindings = listOf(Binding(Trigger.TAP, "commit-a"))),
            groupVariants = listOf(GroupVariant("v", baseGroupId = "g", overrides = listOf(
                VariantOverride("a", trigger = Trigger.LONG_PRESS, effectId = "delete"),
                VariantOverride("a", replaceWithButtonId = "a2")))),
            keyboards = listOf(ok.keyboards[0].copy(groupIds = listOf("v"))))
        val ix = WorkspaceIndex(ws)
        val rg = ix.resolveGroup("v")!!
        val placed = rg.group.placements.first { it.row == 0 && it.column == 0 }.buttonId
        val b = ix.button(placed, rg.derivedButtons)!!
        assertEquals("α", b.presentation.text)
        assertEquals("delete", b.bindings.first { it.trigger == Trigger.LONG_PRESS }.effectId)
    }

    @Test fun val011AmbiguousControls() {
        val ws = ok.btn("del") { it.copy(presentation = Presentation("a")) }
        assertTrue("VAL-011" in errors(ws))
    }

    @Test fun val012BadStyleValues() {
        assertTrue("VAL-012" in errors(ok.btn("a") { it.copy(styleOverride = StyleProperties(background = "red")) }))
        assertTrue("VAL-012" in errors(ok.btn("a") { it.copy(styleOverride = StyleProperties(fontSizeSp = 500f)) }))
    }

    @Test fun val013AssetTypeMismatchAndUnsafePath() {
        val ws = ok.copy(assets = listOf(Asset("snd", AssetType.AUDIO, "audio/wav", "a.wav"))).btn("a") { it.copy(presentation = Presentation("a", imageAssetId = "snd")) }
        assertTrue("VAL-013" in errors(ws))
        assertTrue("VAL-013" in errors(ok.copy(assets = listOf(Asset("x", AssetType.IMAGE, "image/png", "../../etc/passwd")))))
    }

    @Test fun securityHugeSpanCannotOverflowBoundsCheck() {
        val ws = ok.copy(groups = ok.groups.map { it.copy(placements = listOf(Placement("a", 0, 0, rowSpan = Int.MAX_VALUE))) })
        assertTrue("VAL-005" in errors(ws))
    }

    @Test fun securityMimeTypeCannotCarryPathCharacters() {
        fun asset(mime: String) = ok.copy(assets = listOf(Asset("img", AssetType.IMAGE, mime, "img.png")))
        assertTrue("VAL-013" in errors(asset("image/png/../../../files/mollikey/ACTIVE")))
        assertTrue("VAL-013" in errors(asset("text/html")))
        assertTrue("VAL-013" in errors(asset("audio/wav")))  // type mismatch
        assertFalse("VAL-013" in errors(asset("image/png")))
        assertTrue("VAL-012" in errors(ok.copy(layouts = listOf(Layout("l", 1, 3, horizontalGap = 1e9f)))))
    }

    @Test fun warnings014to017() {
        assertTrue("VAL-014" in rules(ok.btn("a") { it.copy(presentation = Presentation()) }))
        val iconOnly = ok.copy(assets = listOf(Asset("ic", AssetType.ICON, "image/png", "ic.png"))).btn("a") { it.copy(presentation = Presentation(iconAssetId = "ic")) }
        assertTrue("VAL-015" in rules(iconOnly))
        assertTrue("VAL-016" in rules(ok.btn("del") { it.copy(bindings = emptyList()) }))
        assertTrue("VAL-017" in rules(ok.copy(layouts = ok.layouts + Layout("spare", 2, 2))))
        assertTrue(Validator.validate(ok.btn("del") { it.copy(bindings = emptyList()) }).isActivatable)
    }

    @Test fun val018SuggestsReuseButNeverMerges() {
        val ws = ok.copy(buttons = ok.buttons + ok.buttons.first { it.id == "a" }.copy(id = "a-copy"))
        val r = Validator.validate(ws)
        assertTrue("VAL-018" in r.rules())
        assertEquals(4, ws.buttons.size)
    }

    @Test fun val019EmptyPayloadOrPolicy() {
        assertTrue("VAL-019" in errors(ok.copy(payloads = listOf(CommunicationPayload("p")))))
        assertTrue("VAL-019" in errors(ok.copy(deliveryPolicies = listOf(DeliveryPolicy("d")))))
    }

    @Test fun val020ComposingMethodWithoutTokens() {
        val ws = ok.copy(languageProfiles = listOf(LanguageProfile("zh", "zh", inputMethod = InputMethodKind.PINYIN)),
            keyboards = listOf(ok.keyboards[0].copy(languageProfileId = "zh")))
        assertTrue("VAL-020" in errors(ws))
    }

    @Test fun val021DuplicateNames() =
        assertTrue("VAL-021" in rules(ok.copy(groups = ok.groups + ok.groups[0].copy(id = "g2", name = "Same"), keyboards = ok.keyboards).let {
            it.copy(groups = it.groups.map { g -> g.copy(name = "Same") })
        }))

    @Test fun validationIsIndependentOfDeclarationOrder() {
        val shuffled = ok.copy(buttons = ok.buttons.reversed(), effects = ok.effects.reversed())
        val broken = ok.btn("a") { it.copy(bindings = listOf(Binding(Trigger.TAP, "nope"))) }
        assertEquals(Validator.validate(ok).issues, Validator.validate(shuffled).issues)
        assertEquals(Validator.validate(broken).issues, Validator.validate(broken.copy(buttons = broken.buttons.reversed())).issues)
    }

    /** Removing any referenced effect is always reported as VAL-002 (generated over every effect). */
    @Test fun removingAnyReferencedEffectIsReported() {
        val ws = Fixtures.builtIn
        val referenced = ws.buttons.flatMap { b -> b.bindings.map { it.effectId } + b.stateVariants.flatMap { v -> v.bindings.orEmpty().map { it.effectId } } }.toSet()
        for (id in referenced) {
            val r = Validator.validate(ws.copy(effects = ws.effects.filter { it.id != id }))
            assertTrue("removing $id", r.errors.any { it.rule == "VAL-002" && "'$id'" in it.message })
        }
    }
}
