package dev.mollikey.app.ui

import dev.mollikey.core.model.InstalledPack
import dev.mollikey.core.model.Kind
import dev.mollikey.core.model.Workspace
import org.junit.Assert.assertEquals
import org.junit.Test

class PackAttributionTest {
    @Test fun anInstalledPackWithABlankNameUsesItsStableId() {
        val pack = InstalledPack("org.example.board", " ", 1, "CC0-1.0", objects = listOf("KEYBOARD:board"))
        assertEquals(pack.id, packOf(Workspace(packs = listOf(pack)), Kind.KEYBOARD, "board"))
    }
}
