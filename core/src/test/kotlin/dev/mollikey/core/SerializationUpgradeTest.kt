package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.Codec
import dev.mollikey.core.runtime.KeyboardSession
import org.junit.Assert.*
import org.junit.Test

class SerializationUpgradeTest {
    @Test fun aConfigurationWrittenByTheOldRuntimeRetainsItsSettingsPackMetadataAndTyping() {
        val json = javaClass.getResource("/compatibility/workspace-serialization-1.8.json")!!.readText()
        val decoded = Codec.decode(json) as Codec.Result.Ok
        val ws = decoded.workspace
        assertEquals(40f, ws.app.keyHeightDp)
        assertEquals(true, ws.app.keyPreview)
        assertEquals("tone", ws.app.feedback!!.soundAssetId)
        assertEquals(60L, ws.app.interaction!!.repeatIntervalMs)
        assertEquals("org.example.compat", ws.packs.single().id)
        assertEquals("0".repeat(64), ws.packs.single().payloadDigest)
        val compiled = Compiler.compile(ws) as CompileResult.Ok
        val editor = FakeEditor()
        val session = KeyboardSession(compiled.bundle, "kb", editor, FakePlatform())
        session.tap("a"); session.tap("⇧"); session.tap("A")
        assertEquals("aA", editor.visible)
        assertEquals(ws, (Codec.decode(Codec.encode(ws)) as Codec.Result.Ok).workspace)
    }
}
