package com.macedonga.visor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Each layer imports only what it may: domain no Android, data and presentation not each other, data not the entry layer. */
class LayersTest {
    @Test fun `no import crosses a layer the wrong way`() {
        val root = File("src/main/kotlin/com/macedonga/visor")
        val found = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val layer = file.relativeTo(root).path.substringBefore(File.separatorChar)
            IMPORT.findAll(file.readText()).map { it.groupValues[1] }.filter { refused(layer, it) }.map { "${file.relativeTo(root)}: $it" }
        }.sorted().toList()
        assertEquals("", found.joinToString("\n"))
    }

    @Test fun `the rules catch each crossing`() {
        assertEquals(true, refused("domain", "android.content.Context"))
        assertEquals(true, refused("domain", "$BASE.data.http.Http"))
        assertEquals(true, refused("presentation", "$BASE.data.pairs.Looks"))
        assertEquals(true, refused("data", "$BASE.presentation.home.HomeViewModel"))
        assertEquals(true, refused("data", "$BASE.entry.MirrorListener"))
        assertEquals(true, refused("data", "$BASE.MainActivity"))
        assertEquals(true, refused("data", "androidx.compose.ui.graphics.ImageBitmap"))
        assertEquals(false, refused("data", "$BASE.domain.model.setup.Place"))
        assertEquals(false, refused("presentation", "androidx.compose.ui.graphics.ImageBitmap"))
        assertEquals(false, refused("entry", "$BASE.data.notifications.NotificationMirror"))
    }

    private fun refused(layer: String, import: String): Boolean = when (layer) {
        "domain" -> import.startsWith("android.") || import.startsWith("androidx.") || import.startsWith("$BASE.data.") ||
            import.startsWith("$BASE.presentation.")
        "presentation" -> import.startsWith("$BASE.data.")
        "data" -> import.startsWith("$BASE.presentation.") || import.startsWith("$BASE.entry.") || import == "$BASE.MainActivity" ||
            import.startsWith("androidx.compose.")
        else -> false
    }

    private companion object {
        const val BASE = "com.macedonga.visor"
        val IMPORT = Regex("^import ([\\w.]+)", RegexOption.MULTILINE)
    }
}
