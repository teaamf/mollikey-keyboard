package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.bridge.WordStore
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.config.PackResult
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.language.PinyinLexicon
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** D60: a pack can bring a Pinyin dictionary; installed, it is merged with the seed and the keyboard types from it. */
class PinyinDictionaryTest {
    @get:Rule val tmp = TemporaryFolder()
    @After fun noDictionary() { PinyinLexicon.installed = null }

    private val dictionary = "# toneless pinyin, word, weight\nxiongmao\t熊猫\t50\nxiong\t熊\t40\nxiong\t兄\t45\nnihao\t你好\t99\n"
    private fun pack(lexicons: Map<String, String> = mapOf("pinyin" to dictionary)) = PackArchive.write(
        "org.example.zh", "Chinese words", 1, licence = "CC-BY-SA-4.0", attribution = "Example", workspace = Workspace(), lexicons = lexicons)

    @Test fun aPackBringsAPinyinDictionaryThatTheKeyboardTypesFrom() {
        assertTrue("not in the seed", PinyinLexicon.seed.exact("xiongmao").isEmpty())
        val s = LocalConfigurationService(GenerationStore(tmp.newFolder("config"))) { Templates.workspace() }
        val r = s.installPack(pack()) as PackResult.Installed
        assertEquals(listOf("pinyin"), r.pack.lexicons)
        assertEquals(dictionary, r.lexicons["pinyin"])
        // The platform keeps it with the word lists and loads it for the keyboard.
        val words = WordStore(tmp.newFolder("words"))
        words.installPack(r.pack.id, r.words, r.lexicons)
        PinyinLexicon.installed = words.pinyinLexicon()
        val ed = FakeEditor(); val c = KeyboardSession(s.draft().bundle!!, "chinese-pinyin", ed, FakePlatform())
        c.type("xiongmao"); c.selectCandidate(0)
        assertEquals("熊猫", ed.visible)
        assertTrue("the seed's words are still there", PinyinLexicon.installed!!.exact("ni").isNotEmpty())
        // Removed with the pack.
        words.removePack(r.pack.id)
        assertTrue(words.pinyinLexicon().exact("xiongmao").isEmpty())
    }

    @Test fun aDictionaryIsCheckedLikeAnyPackFile() {
        fun problems(b: ByteArray) = (PackArchive.read(b) as PackArchive.Read.Refused).problems.joinToString()
        assertTrue(problems(pack(mapOf("wubi" to dictionary))).contains("input method MolliKey doesn't have"))
        assertTrue(problems(pack(mapOf("pinyin" to "# nothing but a comment\n"))).contains("no entries"))
        // Changed after it was listed: size and digest no longer match.
        val good = pack()
        val tampered = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                java.util.zip.ZipInputStream(good.inputStream()).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        val b = z.readBytes().let { if (e.name == "lexicons/pinyin.tsv") it.decodeToString().replace("熊猫", "熊貓").toByteArray() else it }
                        zip.putNextEntry(java.util.zip.ZipEntry(e.name)); zip.write(b); zip.closeEntry()
                    }
                }
            }
        }.toByteArray()
        assertTrue(problems(tampered).contains("lexicons/pinyin.tsv is missing or damaged"))
    }

    @Test fun mergingKeepsTheHigherWeightAndCompletionsStayWithinASyllable() {
        val a = PinyinLexicon.parse("xiong\t熊\t40\nxiong\t兄\t45\n")
        val b = PinyinLexicon.parse("xiong\t熊\t90\nxiongmao\t熊猫\t50\nxiongmaobaobao\t熊猫宝宝\t99\n")
        val m = a.plus(b)
        assertEquals("the higher weight wins", listOf("熊", "兄"), m.exact("xiong"))
        assertEquals("shorter keys first, then most used; not three syllables on", listOf("熊", "兄", "熊猫"), m.completions("xio"))
        assertEquals("nothing for an empty prefix", emptyList<String>(), m.completions(""))
        assertEquals("bad lines are skipped", 0, PinyinLexicon.parse("XIONG\t熊\t1\n\t熊\t1\nxiong\t\t1\n").size)
    }
}
