package com.macedonga.visor.data.webapps

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.SystemClock
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.account.MetaLogin
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.internet.MetaAnswer
import com.macedonga.visor.data.internet.RequestLog
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.data.log.responderScope
import com.macedonga.visor.data.toolkit.BloksScreen
import com.macedonga.visor.data.toolkit.BriefingCards
import com.macedonga.visor.domain.model.log.RequestSource
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseLong
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.PlainDouble
import com.macedonga.visor.domain.util.Wire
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
    private val login: Provider<MetaLogin>,
    private val apps: BriefingCards,
    private val requests: RequestLog,
    private val log: EventLog,
) : Responder {
    private val scope = responderScope(log, "Panels")

    // The last click scripts Meta's cards carried, for when Meta's fetch fails.
    @Volatile private var template: Template? = null

    @Volatile private var meta: Cached? = null

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val reply = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_GET_ENABLED -> connection.send(reply, Wire.message { bytes(1, briefingInfo()) }, messageType = MT_ENABLED)
            MT_OPEN -> {
                val host = runCatching { Host.decode(Wire.parse(message.payload)) }.getOrNull() ?: return
                scope.launch { open(host, reply, connection) }
            }
            MT_PREWARM -> connection.send(reply, Wire.message { varint(1, 0) }, messageType = MT_PREWARMED)
        }
    }

    /** PanelInfo: 1 id, 2 name, 3 ttl s, 4 renderer (Bloks), 5 data provider (DataX), 6 cache policy (enabled). */
    private fun briefingInfo(): ByteArray =
        Wire.message {
            varint(1, BRIEFING.toLong())
            string(2, "Briefing")
            varint(3, TTL_S)
            varint(4, RENDERER_BLOKS)
            varint(5, PROVIDER_DATAX)
            varint(6, CACHE_ENABLED)
        }

    private suspend fun open(host: Host, reply: Int, mux: DataXConnection) {
        val id = requests.start("bloks://glanceables", RequestSource.META)
        val started = System.nanoTime()
        try {
            val ours = apps.all.value
            // Meta's cards failing leaves the apps' ones.
            val g = runCatching { metaCards(host) }.getOrElse { if (ours.isEmpty()) throw it else Glanceables() }
            val hashes = mutableMapOf<String, String>()
            val bloks = Wire.Writer()
            for (p in g.payloads) {
                hashes[p.id] = p.hash
                bloks.message(1) {
                    string(1, p.id)
                    string(2, p.payload)
                    string(3, p.hash)
                }
            }
            Template.of(g.payloads)?.let { template = it }
            val template = template
            for (card in ours) {
                val payload = if (card.detail != null && template != null) template.onto(card) else card.payload
                // The Display keeps a card while its hash stays: the hash of what it gets, click scripts and all.
                hashes[card.key] = md5(payload)
                bloks.message(1) {
                    string(1, card.key)
                    string(2, payload)
                    string(3, hashes.getValue(card.key))
                }
            }
            bloks.string(2, g.preview)
            val gz = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bloks.toByteArray()) } }.toByteArray()

            val data = Wire.Writer()
            data.bytes(1, gz)
            for (c in g.cards) {
                data.message(2) {
                    string(1, c.id)
                    string(2, c.name)
                    string(3, "Shows ${c.name.lowercase()} information")
                    flag(4, c.enabled)
                    string(6, hashes[c.id].orEmpty())
                    string(7, c.icon)
                }
            }
            for (card in ours) {
                data.message(2) {
                    string(1, card.key)
                    string(2, card.name)
                    string(3, "Shows ${card.name}")
                    varint(4, 1)
                    string(6, hashes[card.key].orEmpty())
                    string(7, "drawable://${card.icon}_filled_32")
                }
            }
            // With apps' cards on it, the Display asks again within seconds, so an app's live card keeps up.
            val fresh = g.fresh.let { if (ours.isEmpty()) it else minOf(it, APPS_FRESH_S) }
            data.varint(3, fresh)
            data.varint(4, g.ttl)
            val ms = (System.nanoTime() - started) / 1_000_000f
            val stats = Wire.message { varint(1, OS_ANDROID); float(3, ms) }
            val command = Wire.message {
                varint(1, COMMAND_CREATE)
                varint(2, WIDGET_DATAPAYLOAD)
                bytes(3, stats)
                bytes(10, data.toByteArray())
            }
            mux.send(reply, command, messageType = MT_OPEN)
            requests.finish(id, "from Meta, ${g.payloads.size} cards, and ${ours.size} of apps", failed = false, bytes = gz.size.toLong())
        } catch (error: Exception) {
            requests.finish(id, "failed: ${error.message}", failed = true)
            val details = Wire.message { string(1, error.message ?: "failed") }
            runCatching { mux.send(reply, Wire.message {
                varint(1, COMMAND_ERROR)
                bytes(11, details)
            }, messageType = MT_OPEN) }
        }
    }

    /**
     * Meta's cards for [host], from Meta or from its last answer to the same question while that is fresh: with apps'
     * cards the Display asks every few seconds, and Meta's change far less often.
     */
    private fun metaCards(host: Host): Glanceables {
        val key = listOf(host.versioningId, host.designSystem, host.persist, host.cards.filter { it.enabled }.map { it.id to it.hash }).toString()
        meta?.takeIf { it.key == key && SystemClock.elapsedRealtime() < it.until }?.let { return it.glanceables }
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
    private class Known(val id: String, val name: String, @SerialName("cached_hash") val hash: String)

    private fun fetch(host: Host): Glanceables {
        val locale = Locale.getDefault().toString()
        val here = here()
        val vars = Variables(
            host.versioningId, if (host.device == DEVICE_WRIST) "WRIST" else "GREATWHITE", host.designSystem, TimeZone.getDefault().id, host.requestId,
            locale, locale, here?.first, here?.second,
            if (host.persist) host.cards.filter { it.enabled }.map { Known(it.id, it.name, it.hash) } else null,
        )
        val answer = login.get().graphql("XFBGlanceablesQuery", GLANCEABLES_DOC, VisorJson.encodeToString(vars))
        val data = MetaAnswer.data(answer)
        // Debug builds keep the last answer, the model for cards of Visor's own.
        if (BuildConfig.DEBUG) runCatching { context.filesDir.resolve("glanceables.json").writeText(answer) }
        return VisorJson.decodeFromJsonElement(data["xfb_glanceables"] ?: error("No value for xfb_glanceables"))
    }

    /** The phone's last known place, for the weather; none without the permission. */
    @SuppressLint("MissingPermission")
    private fun here(): Pair<Double, Double>? {
        if (!context.allows(Manifest.permission.ACCESS_COARSE_LOCATION)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        // The newest fix of any enabled provider: fused alone often has none of its own.
        val best = lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time } ?: return null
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
            val scripts = VisorJson.parseToJsonElement(extensions.toString().replace("\\\"$name\\\"", "\\\"${card.key}\\\"").replace(hash, card.detailHash))
            val clickable = JsonObject(payload.tree + (style to JsonObject(root.jsonObject + (EXTENSIONS to scripts))))
            return VisorJson.encodeToString(BloksScreen(payload.copy(tree = clickable)))
        }

        companion object {
            private val EXTENSIONS = String(Character.toChars(133))
            private val HASH = Regex("[0-9a-f]{32}")

            fun of(payloads: List<Payload>): Template? = payloads.filter { it.id.isNotEmpty() }.mapNotNull { p ->
                runCatching {
                    val tree = VisorJson.decodeFromString<BloksScreen>(p.payload).layout.payload.tree!!
                    val scripts = tree.values.first().jsonObject.getValue(EXTENSIONS).jsonArray
                    Template(p.id, HASH.find(scripts.toString())!!.value, scripts)
                }.getOrNull()
            }.sortedBy { it.name != "Stocks" }.firstOrNull()
        }
    }

    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    private class Card(val id: String, val name: String, val enabled: Boolean, val hash: String)

    /** OpenPanel 2 HostInfo: 1 device, 4 Bloks version, 5 design system, 7 panel configs, 8 persist them, 9 request id. */
    private class Host(val device: Long, val versioningId: String, val designSystem: String, val cards: List<Card>, val persist: Boolean, val requestId: String) {
        companion object {
            fun decode(open: Wire.Fields): Host {
                val h = Wire.parse(open.bytes(2))
                val cards = h.repeatedBytes(7).map { Wire.parse(it) }.filter { it.varint(5) == BRIEFING.toLong() }.map {
                    Card(it.bytes(1).decodeToString(), it.bytes(2).decodeToString(), it.varint(4) != 0L, it.bytes(6).decodeToString())
                }
                return Host(h.varint(1), h.bytes(4).decodeToString(), h.bytes(5).decodeToString(), cards, h.varint(8) != 0L, h.bytes(9).decodeToString())
            }
        }
    }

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
        private const val RENDERER_BLOKS = 2L
        private const val PROVIDER_DATAX = 1L
        private const val CACHE_ENABLED = 1L
        private const val COMMAND_CREATE = 0L
        private const val COMMAND_ERROR = 3L
        private const val WIDGET_DATAPAYLOAD = 5L
        private const val OS_ANDROID = 1L
        private const val DEVICE_WRIST = 2L
        private const val GLANCEABLES_DOC = "168198258811666417495687582669"
    }
}
