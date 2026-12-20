package com.macedonga.visor.data.language

import com.macedonga.visor.R
import com.macedonga.visor.data.http.Http
import com.macedonga.visor.data.http.httpRequest
import com.macedonga.visor.data.http.read
import com.macedonga.visor.data.http.within
import com.macedonga.visor.data.media.sizeWords
import com.macedonga.visor.domain.model.settings.LanguageError
import com.macedonga.visor.domain.model.settings.PackOffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** The phone lacks the [bytes] of free space a download needs. */
internal class NoSpace(val bytes: Long) :
    IllegalStateException("the phone needs ${sizeWords(bytes)} free")

/** The zip, resumed where an earlier try stopped, checked against Meta's SHA-256; [spare] bytes stay free beside it. */
internal suspend fun downloadPack(
    offer: PackOffer,
    file: File,
    spare: Long,
    onProgress: (Long) -> Unit
) = withContext(Dispatchers.IO) {
    val part = File(file.path + ".part")
    var have = if (part.exists()) part.length() else 0L
    // A part already whole (the app stopped before the rename) goes straight to the check.
    if (offer.size <= 0 || have < offer.size) {
        val need = offer.size - have + spare
        if (file.absoluteFile.parentFile.usableSpace < need) throw NoSpace(need)
        val request =
            httpRequest(offer.url, if (have > 0) mapOf("Range" to "bytes=$have-") else emptyMap())
        Http.client.within(30_000, 60_000).newCall(request).read { c ->
            when (c.code) {
                206 -> Unit
                200 -> have = 0
                416 -> {
                    part.delete()
                    throw LanguageError(
                        "the download answered 416; try again",
                        R.string.language_err_restart
                    )
                }

                else -> throw LanguageError(
                    "the download answered ${c.code}",
                    R.string.language_err_download,
                    c.code
                )
            }
            FileOutputStream(part, have > 0).use { out ->
                c.body.byteStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    var lastReport = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        have += n
                        if (have - lastReport > 1_000_000) {
                            lastReport = have
                            onProgress(have)
                        }
                    }
                }
            }
        }
    }
    onProgress(have)
    if (offer.sha256.isNotEmpty() && sha256(part) != offer.sha256.lowercase()) {
        part.delete()
        throw LanguageError(
            "the download did not match Meta's checksum; try again",
            R.string.language_err_checksum
        )
    }
    check(part.renameTo(file)) { "could not keep the download" }
}

private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().toHexString()
}
