package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.glasses.protocol.Thrift
import java.util.Base64
import java.util.zip.GZIPInputStream

/**
 * The text the glasses' own OCR read in a photo. ev65's ocrResult is base64 of a gzipped struct: {1 lines, each
 * {1 box, 2 word indices}, 2 words, each {2 text}}, lines top to bottom. Text that is not that is taken as it is.
 */
internal class GlassesOcr(private val thrift: Thrift = Thrift()) {
    /** The lines read, one per line; [raw] itself when it is plain text. */
    fun read(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        return runCatching { lines(text) }.getOrElse { if (BASE64.matches(text)) throw it else text }
    }

    private fun lines(raw: String): String {
        val ocr = thrift.loads(GZIPInputStream(Base64.getDecoder().decode(raw).inputStream()).use { it.readBytes() })
        val words = (ocr[2] as? List<*>).orEmpty().map { it.asStruct()[2].asText() }
        return (ocr[1] as? List<*>).orEmpty().map { line ->
            (line.asStruct()[2] as? List<*>).orEmpty()
                .mapNotNull { words.getOrNull((it as? Long)?.toInt() ?: -1) }.joinToString(" ")
        }.filter { it.isNotBlank() }.joinToString("\n")
    }

    companion object {
        // Gzip in base64 starts with "H4sI".
        private val BASE64 = Regex("H4sI[A-Za-z0-9+/=\\s]*")
    }
}
