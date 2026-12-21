package com.macedonga.visor.data.webapps

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.SystemClock
import com.google.protobuf.UnsafeByteOperations
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.internet.MetaAnswer
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.HostInfo
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.OpenPanel
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.bloksItem
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.bloksPayload
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.cachePrewarmResponse
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.dataPayload
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.errorDetails
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.getEnabledPanelsResponse
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.panelConfig
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.panelInfo
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.stats
import com.macedonga.visor.data.proto.meta.wearable.companion.remoteui.uICommand
import com.macedonga.visor.data.toolkit.BloksScreen
import com.macedonga.visor.data.toolkit.BriefingCards
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseLong
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.PlainDouble
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.util.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPOutputStream
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** svc9002, the Display home's Briefing panel: Meta's XFBGlanceablesQuery cards, then apps' own, gzipped as Bloks. */
@Singleton
class Panels @Inject constructor(
    @ApplicationContext private val context: Context,
    private val login: Provider<DefaultLoginRepository>,
    private val apps: BriefingCards,
    private val requests: DefaultRequestLogRepository,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
) : Responder {
    private val scope = scopes.io("Panels") { log.add("Panels: failed: $it") }

    // The last click scripts Meta's cards carried, for when Meta's fetch fails.
    @Volatile
    private var template: Template? = null

    @Volatile
    private var meta: Cached? = null

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val reply = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_GET_ENABLED -> connection.send(reply, BRIEFING_ENABLED, messageType = MT_ENABLED)
            MT_OPEN -> {
                val host = runCatching { OpenPanel.parseFrom(message.payload).hostInfo }.getOrNull()
                    ?: return
                scope.launch { open(host, reply, connection) }
            }

            MT_PREWARM -> connection.send(
                reply,
                cachePrewarmResponse { reloadNeeded = false }.toByteArray(),
                messageType = MT_PREWARMED
            )
        }
    }

    private suspend fun open(host: HostInfo, reply: Int, mux: DataXConnection) {
        val id = requests.start("bloks://glanceables", GlassesRequest.FROM_META)
        val started = System.nanoTime()
        try {
            val ours = apps.all.value
            // Meta's cards failing leaves the apps' ones.
            val g =
                runSuspendCatching { metaCards(host) }.getOrElse { if (ours.isEmpty()) throw it else Glanceables() }
            val hashes = mutableMapOf<String, String>()
            Template.of(g.payloads)?.let { template = it }
            val template = template
            val bloks = bloksPayload {
                for (p in g.payloads) {
                    hashes[p.id] = p.hash
                    bloksItems += bloksItem {
                        this.id = p.id
                        jsonPayload = p.payload
                        hash = p.hash
                    }
                }
                for (card in ours) {
                    val screen =
                        if (card.detail != null && template != null) template.onto(card) else card.payload
                    // The Display keeps a card while its hash stays: the hash of what it gets, click scripts and all.
                    val screenHash = md5(screen)
                    hashes[card.key] = screenHash
                    bloksItems += bloksItem {
                        this.id = card.key
                        jsonPayload = screen
                        hash = screenHash
                    }
                }
                l0Payload = g.preview
            }
            val gz =
                ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use(bloks::writeTo) }
                    .toByteArray()
            val cardsData = dataPayload {
                payload = UnsafeByteOperations.unsafeWrap(gz)
                for (c in g.cards) {
                    panelConfig += panelConfig {
                        this.id = c.id
                        name = c.name
                        description = "Shows ${c.name.lowercase()} information"
                        enabled = c.enabled
                        hash = hashes[c.id].orEmpty()
                        iconURI = c.icon
                    }
                }
                for (card in ours) {
                    panelConfig += panelConfig {
                        this.id = card.key
                        name = card.name
                        description = "Shows ${card.name}"
                        enabled = true
                        hash = hashes[card.key].orEmpty()
                        iconURI = "drawable://${card.icon}_filled_32"
                    }
                }
                // With apps' cards on it, the Display asks again within seconds, so an app's live card keeps up.
                freshTtlSeconds =
                    (if (ours.isEmpty()) g.fresh else minOf(g.fresh, APPS_FRESH_S)).toInt()
                staleTtlSeconds = g.ttl.toInt()
            }
            val ms = (System.nanoTime() - started) / 1_000_000f
            val answer = uICommand {
                commandValue = COMMAND_CREATE
                widgetValue = WIDGET_DATAPAYLOAD
                stats = stats { companionOS = OS_ANDROID; companionFetchTimeMs = ms }
                data = cardsData
            }
            mux.send(reply, answer.toByteArray(), messageType = MT_OPEN)
            requests.finish(
                id,
                "from Meta, ${g.payloads.size} cards, and ${ours.size} of apps",
                failed = false,
                bytes = gz.size.toLong()
            )
        } catch (error: Exception) {
            requests.finish(id, "failed: ${error.message}", failed = true)
            val answer = uICommand {
                commandValue = COMMAND_ERROR
                this.error = errorDetails { message = error.message ?: "failed" }
            }
            runSuspendCatching { mux.send(reply, answer.toByteArray(), messageType = MT_OPEN) }
        }
    }

    /**
     * Meta's cards for [host], from Meta or from its last answer to the same question while that is fresh: with apps'
     * cards the Display asks every few seconds, and Meta's change far less often.
     */
    private suspend fun metaCards(host: HostInfo): Glanceables {
        val key = listOf(
            host.bloksVersioningId,
            host.designSystemVersion,
            host.persistPanelPreferences,
            enabledCards(host).map { it.id to it.hash }).toString()
        meta?.takeIf { it.key == key && SystemClock.elapsedRealtime() < it.until }
            ?.let { return it.glanceables }
        val g = fetch(host)
        meta = Cached(key, g, SystemClock.elapsedRealtime() + g.fresh * 1_000)
        return g
    }

    private class Cached(val key: String, val glanceables: Glanceables, val until: Long)

    /** Meta's cards: their [payloads], and the list of all there are. */
    @Serializable
    private class Glanceables(
        @SerialName("l1_payload_list") @Serializable(LooseList::class) val payloads: List<Payload> = emptyList(),
        @SerialName("all_glanceables") @Serializable(LooseList::class) val cards: List<Listed> = emptyList(),
        @Serializable(LooseString::class) val preview: String = "",
        @SerialName("fresh_ttl") @Serializable(LooseLong::class) val fresh: Long = FRESH_S,
        @Serializable(LooseLong::class) val ttl: Long = TTL_S,
    )

    /** [payload] is a [BloksScreen] as text. */
    @Serializable
    private class Payload(
        @Serializable(LooseString::class) val id: String = "",
        @SerialName("content_hash") @Serializable(LooseString::class) val hash: String = "",
        @Serializable(LooseString::class) val payload: String = "",
    )

    @Serializable
    private class Listed(
        @Serializable(LooseString::class) val id: String = "",
        @Serializable(LooseString::class) val name: String = "",
        @Serializable(LooseBoolean::class) val enabled: Boolean = false,
        @SerialName("icon_uri") @Serializable(LooseString::class) val icon: String = "",
    )

    @Serializable
    private class Variables(
        @SerialName("bloks_version_id") val versioningId: String,
        @SerialName("device_type") val device: String,
        @SerialName("design_system_version") val designSystem: String,
        val timezone: String,
        @SerialName("request_id") val requestId: String,
        @SerialName("assistant_locale") val assistantLocale: String,
        @SerialName("display_locale") val displayLocale: String,
        @Serializable(PlainDouble::class) val latitude: Double?,
        @Serializable(PlainDouble::class) val longitude: Double?,
        @SerialName("enabled_glanceables") val enabled: List<Known>?,
    )

    @Serializable
    private class Known(
        val id: String,
        val name: String,
        @SerialName("cached_hash") val hash: String
    )

    private fun enabledCards(host: HostInfo) =
        host.panelConfigList.filter { it.panelId == BRIEFING && it.enabled }

    private suspend fun fetch(host: HostInfo): Glanceables {
        val locale = Locale.getDefault().toString()
        val here = here()
        val vars = Variables(
            host.bloksVersioningId,
            if (host.deviceID == DEVICE_WRIST) "WRIST" else "GREATWHITE",
            host.designSystemVersion,
            TimeZone.getDefault().id,
            host.xqplInstanceKey,
            locale,
            locale,
            here?.first,
            here?.second,
            if (host.persistPanelPreferences) enabledCards(host).map {
                Known(
                    it.id,
                    it.name,
                    it.hash
                )
            } else null,
        )
        val answer = login.get()
            .graphql("XFBGlanceablesQuery", GLANCEABLES_DOC, VisorJson.encodeToString(vars))
        val data = MetaAnswer.data(answer)
        // Debug builds keep the last answer, the model for cards of Visor's own.
        if (BuildConfig.DEBUG) runCatching {
            context.filesDir.resolve("glanceables.json").writeText(answer)
        }
        return VisorJson.decodeFromJsonElement(
            data["xfb_glanceables"] ?: error("No value for xfb_glanceables")
        )
    }

    /** The phone's last known place, for the weather; none without the permission. */
    @SuppressLint("MissingPermission")
    private fun here(): Pair<Double, Double>? {
        if (!context.allows(Manifest.permission.ACCESS_COARSE_LOCATION)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        // The newest fix of any enabled provider: fused alone often has none of its own.
        val best = lm.getProviders(true)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time } ?: return null
        // Two decimals, as the Display itself sends them: a kilometre is plenty for the weather.
        return Math.round(best.latitude * 100) / 100.0 to Math.round(best.longitude * 100) / 100.0
    }

    /**
     * The click of one of Meta's cards: scripts on its root that open the Briefing's detail screen, preloaded with the
     * card's name and the hash of its detail. Written for the Display's Bloks version, so they come from Meta's cards
     * of the day. Stocks' carry no location or spoken label.
     */
    private class Template(val name: String, val hash: String, val extensions: JsonArray) {
        /** [card]'s payload with these scripts on its root, naming it and its detail instead. */
        fun onto(card: BriefingCards.Card): String {
            val payload = VisorJson.decodeFromString<BloksScreen>(card.payload).layout.payload
            val (style, root) = checkNotNull(payload.tree).entries.first()
            val scripts = VisorJson.parseToJsonElement(
                extensions.toString().replace("\\\"$name\\\"", "\\\"${card.key}\\\"")
                    .replace(hash, card.detailHash)
            )
            val clickable =
                JsonObject(payload.tree + (style to JsonObject(root.jsonObject + (EXTENSIONS to scripts))))
            return VisorJson.encodeToString(BloksScreen(payload.copy(tree = clickable)))
        }

        companion object {
            private val EXTENSIONS = String(Character.toChars(133))
            private val HASH = Regex("[0-9a-f]{32}")

            fun of(payloads: List<Payload>): Template? =
                payloads.filter { it.id.isNotEmpty() }.mapNotNull { p ->
                    runCatching {
                        val tree =
                            VisorJson.decodeFromString<BloksScreen>(p.payload).layout.payload.tree!!
                        val scripts = tree.values.first().jsonObject.getValue(EXTENSIONS).jsonArray
                        Template(p.id, HASH.find(scripts.toString())!!.value, scripts)
                    }.getOrNull()
                }.sortedBy { it.name != "Stocks" }.firstOrNull()
        }
    }

    private fun md5(text: String) =
        MessageDigest.getInstance("MD5").digest(text.encodeToByteArray())
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val SVC = 9002
        private const val MT_OPEN = 0
        private const val MT_GET_ENABLED = 1
        private const val MT_ENABLED = 2
        private const val MT_PREWARM = 3
        private const val MT_PREWARMED = 4
        private const val BRIEFING = 30
        private const val TTL_S = 3600L
        private const val FRESH_S = 300L
        private const val APPS_FRESH_S = 15L
        private const val RENDERER_BLOKS = 2
        private const val PROVIDER_DATAX = 1
        private const val CACHE_ENABLED = 1
        private const val COMMAND_CREATE = 0
        private const val COMMAND_ERROR = 3
        private const val WIDGET_DATAPAYLOAD = 5
        private const val OS_ANDROID = 1
        private const val DEVICE_WRIST = 2

        private val BRIEFING_ENABLED = getEnabledPanelsResponse {
            panelInfo += panelInfo {
                id = BRIEFING
                name = "Briefing"
                ttlSeconds = TTL_S.toInt()
                rendererType = RENDERER_BLOKS
                dataProviderTypeValue = PROVIDER_DATAX
                dataProviderCachePolicyValue = CACHE_ENABLED
            }
        }.toByteArray()
        private const val GLANCEABLES_DOC = "168198258811666417495687582669"
    }
}
