package com.macedonga.visor.data.backup

import com.macedonga.visor.data.assistant.ChatGptState
import com.macedonga.visor.data.assistant.LiveSlot
import com.macedonga.visor.data.assistant.ProviderSlot
import com.macedonga.visor.data.toolkit.ToolkitState
import com.macedonga.visor.domain.model.assistant.OAuthGrant
import com.macedonga.visor.domain.util.BooleanField
import com.macedonga.visor.domain.util.IntField
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseMap
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.TextField
import com.macedonga.visor.domain.util.TextsField
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * A backup file. The names are its format: files from older versions must still read. Every field may be missing, and
 * null says so: a restore touches only what the file holds.
 */
@Serializable
internal class BackupJson(
    val visor: IntField = null,
    val saved: TextField = null,
    val serial: TextField = null,
    val read: TextField = null,
    /** Values by setting key. */
    val glasses: Map<String, @Serializable(LooseString::class) String?>? = null,
    val updates: BooleanField = null,
    val assistant: AssistantJson? = null,
    val notifications: NotificationsJson? = null,
    val import: TextField = null,
    val albums: AlbumsJson? = null,
    val live: LiveJson? = null,
    val pins: TextsField = null,
    @Serializable(LooseList::class) val integrations: List<IntegrationJson>? = null,
    val credentials: CredentialsJson? = null,
) {
    companion object {
        /** [json] as a backup; a part of the wrong kind, such as a list for an object, counts as missing. */
        fun from(json: JsonObject): BackupJson = VisorJson.decodeFromJsonElement(fitting(json, serializer().descriptor))

        private fun fitting(json: JsonObject, shape: SerialDescriptor): JsonObject = JsonObject(buildMap {
            for ((name, value) in json) {
                val index = shape.getElementIndex(name)
                if (index < 0) continue
                val part = shape.getElementDescriptor(index)
                when (part.kind) {
                    StructureKind.CLASS -> if (value is JsonObject) put(name, fitting(value, part))
                    StructureKind.MAP -> if (value is JsonObject) put(name, value)
                    StructureKind.LIST -> if (value is JsonArray) put(name, value)
                    else -> put(name, value)
                }
            }
        })
    }
}

/** The keys come last and only into an encrypted backup. */
@Serializable
internal class AssistantJson(
    val enabled: BooleanField = null,
    val provider: TextField = null,
    val model: TextField = null,
    val linesModel: TextField = null,
    val baseUrl: TextField = null,
    val webSearch: BooleanField = null,
    val audioInput: BooleanField = null,
    val vision: BooleanField = null,
    val alwaysPhoto: BooleanField = null,
    val voicePhotos: BooleanField = null,
    /** What older backups have for [tts]. */
    val glassesVoice: JsonPrimitive? = null,
    val quietAfterActions: BooleanField = null,
    val speechLanguage: TextField = null,
    val instructions: TextField = null,
    val memoryMinutes: IntField = null,
    val answerWaitSeconds: IntField = null,
    val tts: TextField = null,
    val ttsBaseUrl: TextField = null,
    val ttsModel: TextField = null,
    val ttsVoice: TextField = null,
    /** Empty for none. */
    val liveProvider: TextField = null,
    val liveBaseUrl: TextField = null,
    val liveModel: TextField = null,
    val liveVoice: TextField = null,
    val phraseBaseUrl: TextField = null,
    val phraseModel: TextField = null,
    val apiKey: TextField = null,
    val ttsApiKey: TextField = null,
    val phraseApiKey: TextField = null,
    val chatGpt: TextField = null,
    @Serializable(LooseMap::class) val slots: Map<String, ProviderSlot>? = null,
    val liveApiKey: TextField = null,
    @Serializable(LooseMap::class) val liveSlots: Map<String, LiveSlot>? = null,
)

@Serializable
internal class NotificationsJson(val enabled: BooleanField = null, val onlyLocked: BooleanField = null, val muted: TextsField = null)

@Serializable
internal class AlbumsJson(val photos: TextField = null, val videos: TextField = null, val together: BooleanField = null)

/** The stream key and the Wi-Fi password come last and only into an encrypted backup. */
@Serializable
internal class LiveJson(
    val manual: BooleanField = null,
    val quality: TextField = null,
    val bitrate: IntField = null,
    val frameRate: IntField = null,
    val overlays: TextsField = null,
    val replaySeconds: IntField = null,
    val listen: BooleanField = null,
    val rtmpUrl: TextField = null,
    val rtmpCodec: TextField = null,
    val wifi: TextField = null,
    /** What older backups have for [wifi]. */
    val glassesHost: BooleanField = null,
    val wifiSsid: TextField = null,
    val wifiOpen: BooleanField = null,
    val rtmpKey: TextField = null,
    val wifiPassword: TextField = null,
)

/** An MCP server; id, secret, transport, clientSecret and oauth only in an encrypted backup. */
@Serializable
internal class IntegrationJson(
    val id: TextField = null,
    val name: TextField = null,
    val url: TextField = null,
    val enabled: BooleanField = null,
    val auth: TextField = null,
    val secret: TextField = null,
    val header: TextField = null,
    val off: TextsField = null,
    val transport: TextField = null,
    val clientId: TextField = null,
    val clientSecret: TextField = null,
    val redirect: TextField = null,
    val oauth: OAuthGrant? = null,
)

/** What only an encrypted backup has. Keys are in base64. */
@Serializable
internal class CredentialsJson(
    @Serializable(LooseList::class) val identities: List<IdentityJson>? = null,
    val currentSerial: TextField = null,
    val metaLogin: MetaLoginJson? = null,
    @Serializable(LooseList::class) val bands: List<BandKeyJson>? = null,
    val toolkit: ToolkitState? = null,
    val chatGptPlan: ChatGptState? = null,
    val spotify: SpotifyJson? = null,
    val developer: DeveloperJson? = null,
    val networkClients: NetworkClientsJson? = null,
)

@Serializable
internal class IdentityJson(
    @SerialName("private_key_pem") val privateKeyPem: TextField = null,
    @SerialName("glasses_address") val glassesAddress: TextField = null,
    val serial: TextField = null,
    @SerialName("created_at") val createdAt: TextField = null,
    val provenance: TextField = null,
    val state: TextField = null,
    @SerialName("device_public_key") val devicePublicKey: TextField = null,
)

@Serializable
internal class MetaLoginJson(val frla: TextField = null, val deviceId: TextField = null)

@Serializable
internal class BandKeyJson(
    val serial: TextField = null,
    val address: TextField = null,
    val glasses: TextField = null,
    @SerialName("public_key") val publicKey: TextField = null,
    val key: TextField = null,
)

@Serializable
internal class SpotifyJson(val clientId: TextField = null, val clientSecret: TextField = null)

@Serializable
internal class DeveloperJson(val on: BooleanField = null, val token: TextField = null, val tokenRequired: BooleanField = null)

@Serializable
internal class NetworkClientsJson(
    val on: BooleanField = null,
    val lan: BooleanField = null,
    @Serializable(LooseList::class) val clients: List<NetworkClientJson>? = null,
)

@Serializable
internal class NetworkClientJson(
    val name: TextField = null,
    val hash: TextField = null,
    val scopes: TextsField = null,
    val webhook: TextField = null,
    val topics: TextsField = null,
)
