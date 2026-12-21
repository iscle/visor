package com.macedonga.visor.data.toolkit

import android.content.Context
import android.util.Base64
import com.macedonga.visor.data.glasses.protocol.EphemeralKeyPair
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.domain.util.BooleanField
import com.macedonga.visor.domain.util.IntField
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.SureLong
import com.macedonga.visor.domain.util.TextField
import com.macedonga.visor.domain.util.VisorJson
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.decodeFromJsonElement

/** What Visor set up on one pair for Meta's toolkit: the manifest it signs, and whether the grants went in. */
data class ToolkitPair(
    /** The authority key Visor signs this pair's manifest with, PKCS#8, and its 64-byte public half. */
    val authority: ByteArray,
    val authorityPublic: ByteArray,
    /** The manifest installed: its version and key salt, which the app link's EnableTrust names. */
    val version: Long,
    val salt: ByteArray,
    /** The constellation's id in the device list; kept across versions. */
    val groupId: ByteArray,
    /** The device keys the installed manifest lists, hex, to notice a band added since. */
    val devices: Set<String>,
    val granted: Boolean,
    /** How the manifest was built: one built before [MANIFEST_FORMAT] is built again. */
    val format: Int = MANIFEST_FORMAT,
    /** The signed manifest itself, sent again to a device that holds another. */
    val manifest: ByteArray? = null,
)

/** 5: the manifest is kept, to send again. 4: the band gets it too. 3: wraps made with the authority key. */
const val MANIFEST_FORMAT = 5

/**
 * Visor's toolkit state, sealed with a key in the phone's keystore: one app key for every pair (the key Visor's app
 * links prove on svc79), whether the person allowed the setup, and each pair's [ToolkitPair] by serial.
 */
@Singleton
class ToolkitStore @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "toolkit.sealed")
    private val sealer = KeystoreSealer(alias = "visor.toolkit")

    /** The app key, made the first time: the private key and its 64-byte public half. */
    @Synchronized
    fun appKey(): Pair<PrivateKey, ByteArray> {
        val state = read()
        val kept = state.appKey
        if (!kept.isNullOrEmpty()) return pkcs8(
            Base64.decode(
                kept,
                Base64.NO_WRAP
            )
        ) to checkNotNull(state.appPublic) { "no public half" }.hexToByteArray()
        val made = EphemeralKeyPair.generate()
        write(
            state.copy(
                appKey = Base64.encodeToString(made.privateKey.encoded, Base64.NO_WRAP),
                appPublic = made.publicKey64.toHexString()
            )
        )
        return made.privateKey to made.publicKey64
    }

    @get:Synchronized
    @set:Synchronized
    var allowed: Boolean
        get() = read().allowed == true
        set(value) = write(read().copy(allowed = value))

    @Synchronized
    fun pair(serial: String): ToolkitPair? = read().pairs[serial]?.pair()

    @Synchronized
    fun save(serial: String, pair: ToolkitPair) {
        val state = read()
        write(state.copy(pairs = state.pairs + (serial to PairState(pair))))
    }

    /** The unsealed toolkit state for an encrypted backup, or null when none is saved. */
    @Synchronized
    internal fun exportState(): ToolkitState? =
        if (file.exists()) runCatching { read() }.getOrNull() else null

    /** Restores toolkit state from an encrypted backup before resealing: fails on an app key that does not read, and leaves out a pair that does not. */
    @Synchronized
    internal fun importState(state: ToolkitState) {
        if (!state.appKey.isNullOrEmpty()) pkcs8(Base64.decode(state.appKey, Base64.NO_WRAP))
        write(state.copy(pairs = state.pairs.filterValues { runCatching { pkcs8(it.pair().authority) }.isSuccess }))
    }

    private fun read(): ToolkitState =
        if (file.exists()) VisorJson.decodeFromString(
            sealer.unseal(file.readBytes()).decodeToString()
        ) else ToolkitState()

    private fun write(state: ToolkitState) {
        val next = File(file.path + ".new")
        next.writeBytes(sealer.seal(VisorJson.encodeToString(state).encodeToByteArray()))
        check(next.renameTo(file) || (file.delete() && next.renameTo(file))) { "could not keep the toolkit state" }
    }

    companion object {
        fun pkcs8(encoded: ByteArray): PrivateKey =
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(encoded))
    }
}

/** The toolkit state as the sealed file and a backup have it: private keys in base64, the rest in hex. */
@Serializable
internal data class ToolkitState(
    @SerialName("app_key") val appKey: TextField = null,
    @SerialName("app_pub") val appPublic: TextField = null,
    val allowed: BooleanField = null,
    @Serializable(PairStates::class) val pairs: Map<String, PairState> = emptyMap(),
)

@Serializable
internal class PairState(
    val authority: String,
    @SerialName("authority_pub") val authorityPublic: String,
    @Serializable(SureLong::class) val version: Long,
    val salt: String,
    val group: String,
    val devices: String = "",
    @Serializable(LooseBoolean::class) val granted: Boolean = false,
    /** Missing before there were formats. */
    val format: IntField = null,
    val manifest: String = "",
) {
    constructor(p: ToolkitPair) : this(
        Base64.encodeToString(p.authority, Base64.NO_WRAP),
        p.authorityPublic.toHexString(),
        p.version,
        p.salt.toHexString(),
        p.groupId.toHexString(),
        p.devices.joinToString(","),
        p.granted,
        p.format,
        p.manifest?.let { Base64.encodeToString(it, Base64.NO_WRAP) }.orEmpty(),
    )

    fun pair() = ToolkitPair(
        authority = Base64.decode(authority, Base64.NO_WRAP),
        authorityPublic = authorityPublic.hexToByteArray(),
        version = version,
        salt = salt.hexToByteArray(),
        groupId = group.hexToByteArray(),
        devices = devices.split(',').filter { it.isNotEmpty() }.toSet(),
        granted = granted,
        format = format ?: 1,
        manifest = manifest.takeIf { it.isNotEmpty() }?.let { Base64.decode(it, Base64.NO_WRAP) },
    )
}

/** The pairs that read: one that does not is as good as not set up, and takes nothing else with it. */
private object PairStates : JsonTransformingSerializer<Map<String, PairState>>(
    MapSerializer(
        String.serializer(),
        PairState.serializer()
    )
) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        JsonObject(
            (element as? JsonObject).orEmpty()
                .filterValues { runCatching { VisorJson.decodeFromJsonElement<PairState>(it) }.isSuccess })
}
