package dev.mollikey.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Bytecode verification via `javap`: zero network APIs and ClipboardManager confined strictly to RecentClips. */
class BytecodePrivacyAndOfflineGuardTest {
    @Test
    fun coreAndAppClassfilesStayOfflineAndConfineClipboardManager() {
        val javap = resolveJavap()
        val classRoots = resolveClassRoots()
        assertTrue("Expected compiled :core and :app class roots, got $classRoots", classRoots.size >= 2)

        val classFiles = classRoots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "class" }.toList()
        }.sortedBy { it.path }
        assertTrue("No compiled class files found under $classRoots", classFiles.isNotEmpty())

        val violations = mutableListOf<String>()
        val forbiddenNetworkRef = Regex("""\b(?:java|javax)/net/[A-Za-z0-9_/$]+|\bandroid/net/(?!Uri(?:[;/$]|\b))[A-Za-z0-9_/$]+""")
        val clipboardRef = Regex("""\bandroid/content/ClipboardManager\b""")

        for (batch in classFiles.chunked(40)) {
            val cmd = listOf(javap, "-c", "-p") + batch.map { it.absolutePath }
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val output = proc.inputStream.bufferedReader().readText()
            val exit = proc.waitFor()
            assertTrue("javap exited with $exit: $output", exit == 0)

            var currentClass = "<unknown>"
            for (line in output.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("Compiled from ") || trimmed.startsWith("public ") || trimmed.startsWith("final ") || trimmed.startsWith("class ") || trimmed.startsWith("interface ")) {
                    if ("dev.mollikey." in trimmed) currentClass = trimmed
                }
                forbiddenNetworkRef.find(line)?.let { m ->
                    violations += "$currentClass -> forbidden network reference '${m.value}' ($trimmed)"
                }
                if (clipboardRef.containsMatchIn(line) && !currentClass.contains("RecentClips")) {
                    violations += "$currentClass -> ClipboardManager outside RecentClips ($trimmed)"
                }
            }
        }
        assertTrue("Bytecode guard violations:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    private fun resolveJavap(): String {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        val exe = if (osName.contains("win")) "javap.exe" else "javap"
        val home = System.getProperty("java.home") ?: return exe
        val javaHome = File(home, "bin/$exe")
        if (javaHome.isFile) return javaHome.absolutePath
        val parentBin = File(home).parentFile?.resolve("bin/$exe")
        if (parentBin?.isFile == true) return parentBin.absolutePath
        return exe
    }

    private fun resolveClassRoots(): List<File> {
        val candidates = listOf(
            "build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes/dev/mollikey",
            "app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes/dev/mollikey",
            "../core/build/classes/kotlin/main/dev/mollikey",
            "core/build/classes/kotlin/main/dev/mollikey",
        )
        return candidates.map(::File).filter { it.isDirectory }.distinctBy { it.canonicalPath }
    }
}
