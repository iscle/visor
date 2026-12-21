package com.macedonga.visor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Names are imported, not written out: a qualified name stays only where its short one would mean something else. */
class ImportsTest {
    @Test fun `no qualified name where an import would do`() {
        val found = listOf("src/main/kotlin", "src/debug/kotlin", "src/test/kotlin").map(::File).flatMap { root ->
            root.walkTopDown().filter { it.extension == "kt" }.flatMap { file -> written(file).map { "${file.relativeTo(root)}: $it" } }
        }
        assertEquals("", found.joinToString("\n"))
    }

    @Test fun `the scan sees a qualified name and lets a clash be`() {
        val file = File.createTempFile("Probe", ".kt").apply { deleteOnExit() }
        file.writeText(
            """
            package com.macedonga.visor
            import com.macedonga.visor.R
            val a = java.io.File("x")
            val b = android.R.string.ok
            val c = java.lang.Long.MAX_VALUE
            val d = "java.io.File in a string"
            val e = ${"\"\"\""}
                java.util.UUID in a raw string
            ${"\"\"\""}
            """.trimIndent(),
        )
        assertEquals(listOf("java.io.File"), written(file))
    }

    /** The qualified names in [file]'s code, outside strings, comments and the imports, that an import would shorten. */
    private fun written(file: File): List<String> {
        val text = file.readText()
        val imports = IMPORT.findAll(text).map { it.groupValues[1] }.toSet()
        val declared = DECLARED.findAll(text).map { it.groupValues[1] }.toSet()
        val code = text.replace(RAW, ::blank).replace(STRING, ::blank).replace(COMMENT, ::blank)
            .lines().filterNot { it.trimStart().startsWith("import ") || it.trimStart().startsWith("package ") }.joinToString("\n")
        return QUALIFIED.findAll(code).map { it.groupValues[1] + "." + it.groupValues[2] }.filter { name ->
            val short = name.substringAfterLast('.')
            name !in KOTLIN_NAMES && short !in declared && imports.none { it != name && it.substringAfterLast('.') == short }
        }.distinct().toList()
    }

    private fun blank(match: MatchResult) = match.value.map { if (it == '\n') '\n' else ' ' }.joinToString("")

    private companion object {
        val ROOTS = "(?:com\\.macedonga|javax?|kotlinx?|okhttp3|okio|androidx?|org|dagger)"
        val QUALIFIED = Regex("(?<![\\w.$])($ROOTS(?:\\.[a-z_]\\w*)*)\\.([A-Z]\\w*|[a-z]\\w*(?=\\s*[({<]))")
        val IMPORT = Regex("^import ([\\w.]+)", RegexOption.MULTILINE)
        val DECLARED = Regex("(?:class|object|interface|typealias)\\s+(\\w+)")
        val RAW = Regex("\"\"\"[\\s\\S]*?\"\"\"")
        val STRING = Regex("\"(?:\\\\.|[^\"\\\\\\n])*\"")
        val COMMENT = Regex("//[^\\n]*|/\\*[\\s\\S]*?\\*/")

        // Imported, these would hide Kotlin's own.
        val KOTLIN_NAMES = setOf("Boolean", "Double", "Float", "Long", "String", "Number", "Short", "Byte", "Object").map { "java.lang.$it" }.toSet() +
            setOf("List", "Map", "Set", "Collection", "Iterator", "Comparator").map { "java.util.$it" }
    }
}
