package com.macedonga.visor.data.band

import android.content.Context
import android.util.Base64
import android.util.Log
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.domain.model.band.KnownBand
import com.macedonga.visor.domain.repository.band.BandRecordRepository
import com.macedonga.visor.domain.util.VisorJson
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement

/** The bands set up here, kept apart from the glasses' identity store so the home never takes one for a pair. */
@Singleton
class DefaultBandRecordRepository @Inject constructor(@ApplicationContext context: Context) : BandRecordRepository {
    private val file = File(context.filesDir, "bands.json")
    private val sealer = KeystoreSealer(alias = "visor.band")

    // Set when bands.json, or a band in it, cannot be read; the next write keeps it aside as bands.json.bad first.
    private var unreadable = false
    private val _all = MutableStateFlow(read())
    val all: StateFlow<List<BandRecord>> = _all.asStateFlow()

    private val _known = MutableStateFlow(known(_all.value))
    override val known: StateFlow<List<KnownBand>> = _known.asStateFlow()

    fun forGlasses(serial: String?): BandRecord? =
        serial?.let { s -> _all.value.firstOrNull { it.glasses == s } }

    @Synchronized
    fun save(band: BandRecord) {
        // One band per Display.
        _all.value =
            _all.value.filter { it.serial != band.serial && (band.glasses == null || it.glasses != band.glasses) } + band
        _known.value = known(_all.value)
        write()
    }

    private fun known(bands: List<BandRecord>) = bands.map { KnownBand(it.serial, it.glasses) }

    private fun read(): List<BandRecord> {
        if (!file.exists()) return emptyList()
        return runCatching {
            VisorJson.decodeFromString<List<JsonElement>>(file.readText()).mapNotNull { o ->
                runCatching { band(VisorJson.decodeFromJsonElement(o)) }.getOrElse(::keepAside)
            }
        }.getOrElse(::keepAside).orEmpty()
    }

    private fun keepAside(error: Throwable): Nothing? {
        Log.w("Visor", "bands.json cannot be read", error)
        unreadable = true
        return null
    }

    private fun band(b: BandJson) = BandRecord(
        serial = b.serial,
        address = b.address,
        publicKey = b.publicKey.takeIf { it.isNotEmpty() }
            ?.let { Base64.decode(it, Base64.NO_WRAP) },
        glasses = b.glasses.takeIf { it.isNotEmpty() },
        key = b.key.takeIf { it.isNotEmpty() }
            ?.let { sealer.unseal(Base64.decode(it, Base64.NO_WRAP)) },
    )

    private fun write() {
        if (unreadable) {
            runCatching {
                file.copyTo(
                    File(file.parentFile, "${file.name}.bad"),
                    overwrite = true
                )
            }.onFailure {
                Log.w("Visor", "bands.json could not be kept aside", it)
                return
            }
            unreadable = false
        }
        val list = _all.value.map { b ->
            BandJson(
                b.serial,
                b.address,
                b.glasses.orEmpty(),
                b.publicKey?.let { Base64.encodeToString(it, Base64.NO_WRAP) }.orEmpty(),
                b.key?.let { Base64.encodeToString(sealer.seal(it), Base64.NO_WRAP) }.orEmpty(),
            )
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(VisorJson.encodeToString(list))
        tmp.renameTo(file)
    }
}

/** A band as bands.json has it: the keys in base64, [key] sealed, and "" for what it has not. */
@Serializable
private class BandJson(
    val serial: String,
    val address: String,
    val glasses: String = "",
    @SerialName("public_key") val publicKey: String = "",
    val key: String = "",
)
