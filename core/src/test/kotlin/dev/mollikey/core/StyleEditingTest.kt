package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.StyleLook
import dev.mollikey.core.edit.StyleUser
import dev.mollikey.core.edit.ThemeSlot
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Visual editor, Theme/Style slice (D37): a StyleProfile is the reusable base (editing it edits it everywhere), a Theme
 * only holds references, overrides are local exceptions, and "Create independent copy" really is independent.
 */
class StyleEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun LocalConfigurationService.ws() = draft().workspace!!
    private fun LocalConfigurationService.key(id: String, keyboard: String = "english", group: String = "latin") =
        draft().bundle!!.keyboard(keyboard).groups.getValue(group).keys.first { it.buttonId == id }
    private fun LocalConfigurationService.bg(id: String) = key(id).base.style.background
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")

    private val ocean = "#FF003366"; private val green = "#FF006633"; private val wine = "#FF660033"
    private val red = "#FF8B0000"; private val yellow = "#FFFFEB3B"; private val night = "#FF000814"

    /**
     * The owner's chain: create a profile → assign it to a theme → the theme to a keyboard → a group override → a
     * button override → change the shared profile (every dependent follows) → detach one user (it stops following).
     */
    @Test fun themeAndStyleChainFromScratch() {
        val s = svc()
        val style = s.createStyleProfile("Ocean").ok().createdId!!
        s.setStyleProfileLook(style, StyleLook.NORMAL, StyleProperties(background = ocean, foreground = "#FFFFFFFF")).ok()
        val surface = s.createStyleProfile("Ocean surface").ok().createdId!!
        s.setStyleProfileLook(surface, StyleLook.NORMAL, StyleProperties(background = night)).ok()
        val theme = s.createTheme("Ocean").ok().createdId!!
        s.setThemeStyle(theme, ThemeSlot.BUTTON, style).ok()
        s.setThemeStyle(theme, ThemeSlot.KEYBOARD, surface).ok()
        s.setTheme("english", theme).ok()
        assertEquals(ocean, s.bg("key-q"))
        assertEquals(night, s.draft().bundle!!.keyboard("english").surface.background)

        s.setGroupStyleOverride("latin", StyleProperties(foreground = yellow)).ok()
        assertEquals("the group override is sparse: text colour only", yellow, s.key("key-q").base.style.foreground)
        assertEquals(ocean, s.bg("key-q"))
        s.setButtonStyleOverride("key-w", StyleProperties(background = red)).ok()
        assertEquals(red, s.bg("key-w"))

        s.setButtonStyleProfile("key-r", style).ok()
        val usage = s.styleUsage(style)!!
        assertEquals(listOf("key-r"), usage.buttons)
        assertEquals(listOf(theme to ThemeSlot.BUTTON), usage.themes)
        assertTrue(usage.keyboards.contains("english"))

        s.setStyleProfileLook(style, StyleLook.NORMAL, StyleProperties(background = green, foreground = "#FFFFFFFF")).ok()
        assertEquals("shared edit reaches the theme's keys", green, s.bg("key-q"))
        assertEquals("and keys that use it directly", green, s.bg("key-r"))
        assertEquals("a local override still wins", red, s.bg("key-w"))

        val copy = s.detachStyle(StyleUser.OfButton("key-r")).ok().createdId!!
        assertEquals(copy, s.ws().buttons.single { it.id == "key-r" }.styleProfileId)
        s.setStyleProfileLook(style, StyleLook.NORMAL, StyleProperties(background = wine)).ok()
        assertEquals(wine, s.bg("key-q"))
        assertEquals("the detached key no longer follows shared edits", green, s.bg("key-r"))
    }

    /** Negative control 1: a local override (keyboard, group, button, state variant) never edits a StyleProfile. */
    @Test fun localOverridesNeverMutateProfiles() {
        val s = svc()
        val before = s.ws().styleProfiles
        s.setButtonStyleProfile("key-q", "accent-key").ok()
        s.setButtonStyleOverride("key-q", StyleProperties(background = red)).ok()
        s.setGroupStyleOverride("latin", StyleProperties(foreground = yellow)).ok()
        s.setKeyboardStyleOverride("english", StyleProperties(cornerRadiusDp = 2f)).ok()
        s.setVariantStyleOverride("key-q", listOf(StateCondition("case", "upper")), StyleProperties(borderWidthDp = 3f)).ok()
        assertEquals(before, s.ws().styleProfiles)
    }

    /** Negative control 2: choosing a theme or a theme slot changes references only. */
    @Test fun reassigningThemesNeverMutatesThemesOrProfiles() {
        val s = svc()
        val themes = s.ws().themes; val profiles = s.ws().styleProfiles
        s.setTheme("english", "light").ok()
        s.setTheme("english", "high-contrast").ok()
        assertEquals("choosing a theme for a keyboard edits no theme", themes, s.ws().themes)
        s.setThemeStyle("light", ThemeSlot.BUTTON, "accent-key").ok()
        assertEquals("a slot change edits no profile", profiles, s.ws().styleProfiles)
        assertEquals(themes.filter { it.id != "light" }, s.ws().themes.filter { it.id != "light" })
    }

    /** Negative control 3: a shared profile edit reaches every user and creates no private copy. */
    @Test fun aSharedProfileEditReachesEveryUserInEveryKeyboard() {
        val s = svc()
        val users = s.styleUsage("command-key")!!
        assertTrue("command-key is shared: ${users.buttons}", users.buttons.size > 2 && users.keyboards.size > 2)
        val count = s.ws().styleProfiles.size
        s.setStyleProfileLook("command-key", StyleLook.NORMAL, StyleProperties(background = wine)).ok()
        assertEquals(count, s.ws().styleProfiles.size)
        val bundle = s.draft().bundle!!
        val compiled = bundle.keyboards.flatMap { k -> k.groups.values.flatMap { it.keys } }.filter { it.buttonId in users.buttons }
        assertTrue(compiled.isNotEmpty())
        compiled.forEach { k ->
            val own = s.ws().buttons.single { it.id == k.buttonId }.styleOverride?.background
            assertEquals(k.buttonId, own ?: wine, k.base.style.background)
        }
    }

    /** Negative control 4: the pressed look is its own layer; setting it never changes the normal look. */
    @Test fun thePressedLookIsNeverBakedIntoTheNormalLook() {
        val s = svc()
        s.setButtonStyleProfile("key-q", "command-key").ok()
        val normal = s.key("key-q").base.style
        val profileNormal = s.ws().styleProfiles.single { it.id == "command-key" }.normal
        s.setStyleProfileLook("command-key", StyleLook.PRESSED, StyleProperties(background = red)).ok()
        assertEquals(normal, s.key("key-q").base.style)
        assertEquals(red, s.key("key-q").base.pressedStyle.background)
        assertEquals(profileNormal, s.ws().styleProfiles.single { it.id == "command-key" }.normal)
        s.setStyleProfileLook("command-key", StyleLook.PRESSED, StyleProperties()).ok()
        assertNull("an empty look is removed, not kept as an empty layer", s.ws().styleProfiles.single { it.id == "command-key" }.pressed)
    }

    /** Negative control 5: a state variant's look applies only while its state holds. */
    @Test fun aStateVariantLookAppliesOnlyWhileItsStateHolds() {
        val s = svc()
        s.setVariantStyleOverride("key-q", listOf(StateCondition("case", "upper")), StyleProperties(background = red)).ok()
        val k = s.key("key-q")
        assertNotEquals(red, k.face(mapOf("case" to "lower", "caps-lock" to "off")).style.background)
        assertEquals(red, k.face(mapOf("case" to "upper", "caps-lock" to "off")).style.background)
        assertNotEquals(red, k.base.style.background)
    }

    /** Negative control 6: a detached copy is independent in both directions, for keys, groups and theme slots. */
    @Test fun aDetachedCopyIsIndependentInBothDirections() {
        val s = svc()
        s.setTheme("english", "dark").ok()
        val copy = s.detachStyle(StyleUser.OfTheme("dark", ThemeSlot.BUTTON)).ok().createdId!!
        assertNotEquals("dark-key", copy)
        assertEquals(copy, s.ws().themes.single { it.id == "dark" }.buttonStyleId)
        assertEquals("the copy starts identical", s.ws().styleProfiles.single { it.id == "dark-key" }.copy(id = copy, name = null),
            s.ws().styleProfiles.single { it.id == copy }.copy(name = null))
        s.setStyleProfileLook("dark-key", StyleLook.NORMAL, StyleProperties(background = wine)).ok()
        assertNotEquals("original edits don't reach the copy", wine, s.bg("key-q"))
        s.setStyleProfileLook(copy, StyleLook.NORMAL, StyleProperties(background = green)).ok()
        assertEquals(green, s.bg("key-q"))
        assertEquals("copy edits don't reach the original", wine, s.ws().styleProfiles.single { it.id == "dark-key" }.normal.background)

        s.setGroupStyleProfile("latin", "command-key").ok()
        val groupCopy = s.detachStyle(StyleUser.OfGroup("latin")).ok().createdId!!
        assertEquals(groupCopy, s.ws().groups.single { it.id == "latin" }.styleProfileId)
        assertTrue(s.detachStyle(StyleUser.OfButton("key-q")) is EditResult.Unavailable)  // nothing to detach yet
    }

    /** D37: key styles cascade through keyboard and group; surfaces come from the theme only. */
    @Test fun groupAndKeyboardStylesStyleKeysNotSurfaces() {
        val s = svc()
        val surface = s.draft().bundle!!.keyboard("english").groups.getValue("latin").surface
        s.setGroupStyleOverride("latin", StyleProperties(background = red)).ok()
        s.setKeyboardStyleOverride("english", StyleProperties(background = yellow)).ok()
        val g = s.draft().bundle!!.keyboard("english").groups.getValue("latin")
        assertEquals("surface unchanged", surface, g.surface)
        assertEquals("group beats keyboard for keys", red, g.keys.first { it.buttonId == "key-q" }.base.style.background)
        s.setGroupStyleOverride("latin", null).ok()
        assertEquals(yellow, s.bg("key-q"))
        val t = s.createTheme("Surfaces").ok().createdId!!
        val p = s.createStyleProfile("Wine surface").ok().createdId!!
        s.setStyleProfileLook(p, StyleLook.NORMAL, StyleProperties(background = wine)).ok()
        s.setThemeStyle(t, ThemeSlot.GROUP, p).ok(); s.setTheme("english", t).ok()
        assertEquals(wine, s.draft().bundle!!.keyboard("english").groups.getValue("latin").surface.background)
    }

    @Test fun refusalsNameWhatIsMissing() {
        val s = svc()
        assertEquals(EditResult.Unavailable("There is no style 'nope'"), s.setThemeStyle("dark", ThemeSlot.BUTTON, "nope"))
        assertEquals(EditResult.Unavailable("There is no theme 'nope'"), s.copyTheme("nope"))
        assertEquals(EditResult.Unavailable("A style needs a name"), s.createStyleProfile(" "))
        val copy = s.copyTheme("dark").ok().createdId!!
        val t = s.ws().themes.single { it.id == copy }
        assertEquals("a theme copy shares its profiles", s.ws().themes.single { it.id == "dark" }.copy(id = copy, name = t.name), t)
    }
}
