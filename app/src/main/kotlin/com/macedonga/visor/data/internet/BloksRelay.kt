package com.macedonga.visor.data.internet

import android.content.Context
import com.google.protobuf.UnsafeByteOperations
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.smartglass.graphql.BloksAsyncComponentQueryRequest
import com.macedonga.visor.data.proto.meta.smartglass.graphql.bloksAsyncComponentQueryResponse
import com.macedonga.visor.data.toolkit.BloksPayload
import com.macedonga.visor.data.toolkit.BloksScreen
import com.macedonga.visor.data.toolkit.BriefingCards
import com.macedonga.visor.data.toolkit.DatLayout
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseObject
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.PlainDouble
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * svc43, smartglasses_graphql_query: the Display's System UI, Utilities and AI History draw some screens from Meta's
 * server through the phone, the Glanceables (weather, sports, stocks) among them. A Bloks component request (type 9) or
 * action (type 11) names an app id and its params; the phone runs Meta's persisted query with the user's login and
 * hands back the bundle gzipped (type 10 or 12). `com.bloks.fox_edge.*` gets an empty answer, as from the Meta app.
 */
@Singleton
class BloksRelay @Inject constructor(
    @ApplicationContext private val context: Context,
    private val login: Provider<DefaultLoginRepository>,
    private val cards: BriefingCards,
    private val requests: DefaultRequestLogRepository,
    log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
) : Responder {
    private val scope = scopes.io("Bloks") { log.add("Bloks: failed: $it") }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val type = message.info.messageType
        val query = QUERIES[type] ?: return
        val request =
            runCatching { Request(BloksAsyncComponentQueryRequest.parseFrom(message.payload)) }.getOrNull()
                ?: return
        val reply = DataXConnection.mirror(message.info.channelId)
        scope.launch { serve(request, query, reply, connection) }
    }

    private suspend fun serve(r: Request, q: Query, reply: Int, mux: DataXConnection) {
        val id =
            requests.start("bloks://${r.message.bloksAppID}", GlassesRequest.FROM_META, type(r).orEmpty())
        if (r.message.bloksAppID.isEmpty() || r.message.bloksAppID.startsWith("com.bloks.fox_edge.")) {
            mux.send(reply, ByteArray(0), messageType = q.answer)
            requests.finish(id, "empty, as the Meta app answers", failed = false)
            return
        }
        if (r.message.bloksAppID == DatLayout.CARD_CLICK) {
            val clicked = cardClick(r)
            val gz =
                ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(DONE.toByteArray()) } }
                    .toByteArray()
            mux.send(
                reply,
                bloksAsyncComponentQueryResponse {
                    bloksBundleComponentQuery = UnsafeByteOperations.unsafeWrap(gz)
                }.toByteArray(),
                messageType = q.answer
            )
            requests.finish(
                id,
                clicked?.let { "a click on ${it.second} for ${it.first.app}" }
                    ?: "a click on a card no app has",
                failed = clicked == null)
            return
        }
        val app = card(r)
        if (app != null) {
            val gz = ByteArrayOutputStream().also { out ->
                GZIPOutputStream(out).use {
                    it.write(
                        detail(
                            r,
                            app
                        ).toByteArray()
                    )
                }
            }.toByteArray()
            mux.send(
                reply,
                bloksAsyncComponentQueryResponse {
                    bloksBundleComponentQuery = UnsafeByteOperations.unsafeWrap(gz)
                }.toByteArray(),
                messageType = q.answer
            )
            requests.finish(id, "from ${app.app}", failed = false, bytes = gz.size.toLong())
            return
        }
        try {
            val bundle = fetch(r, q)
            // Debug builds keep the Briefing's detail screens, the model for apps' own.
            if (BuildConfig.DEBUG && r.message.bloksAppID.contains("Glanceables")) {
                runCatching {
                    context.filesDir.resolve(
                        "bloks-${
                            r.message.bloksAppID.substringAfterLast(
                                '.'
                            )
                        }${type(r)?.let { "-$it" }.orEmpty()}.json"
                    ).writeText(
                        VisorJson.encodeToString(
                            Kept(
                                r.message.paramsMap,
                                q.answer,
                                bundle
                            )
                        )
                    )
                }
            }
            val gz =
                ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bundle.toByteArray()) } }
                    .toByteArray()
            mux.send(
                reply,
                bloksAsyncComponentQueryResponse {
                    bloksBundleComponentQuery = UnsafeByteOperations.unsafeWrap(gz)
                }.toByteArray(),
                messageType = q.answer
            )
            requests.finish(id, "from Meta", failed = false, bytes = gz.size.toLong())
        } catch (error: Exception) {
            requests.finish(id, "failed: ${error.message}", failed = true)
            runSuspendCatching { mux.sendStatus(reply, INTERNAL_ERROR) }
        }
    }

    // The card a Briefing request is for, named by the data type its click preloaded.
    private fun type(r: Request): String? = r.briefing?.type?.takeIf { it.isNotEmpty() }

    // An app's Briefing card whose detail the Briefing asks for.
    private fun card(r: Request): BriefingCards.Card? {
        if (!r.message.bloksAppID.endsWith(DETAIL_QUERY)) return null
        return type(r)?.let(cards::byKey)?.takeIf { it.detail != null }
    }

    // A click in the detail of an app's card, passed on to the app.
    private fun cardClick(r: Request): Pair<BriefingCards.Card, String>? {
        val clicked = r.briefing?.clicked ?: return null
        if (clicked.id.isEmpty() || !cards.click(clicked.card, clicked.id)) return null
        return cards.byKey(clicked.card)?.let { it to clicked.id }
    }

    // The detail as Meta's server answers it: one component, its tree the app's.
    private fun detail(r: Request, card: BriefingCards.Card): String {
        val screen = BloksScreen(
            BloksPayload(
                data = JsonArray(emptyList()),
                tree = VisorJson.parseToJsonElement(card.detail!!).jsonObject
            )
        )
        val consumed =
            r.message.paramsMap["params"]?.let { runCatching { VisorJson.parseToJsonElement(it).jsonObject.keys }.getOrNull() }
                .orEmpty()
        val answer = Answer(
            VisorJson.encodeToString(Components(listOf(Component("component", screen)))),
            consumed.associateWith { it },
            r.message.bloksAppID
        )
        return VisorJson.encodeToString(Answers(listOf(answer)))
    }

    @Serializable
    private class Answers(@SerialName("component_query_responses") val answers: List<Answer>)

    /** [payload] is [Components] as text. */
    @Serializable
    private class Answer(
        val payload: String,
        @SerialName("consumed_params") val consumed: Map<String, String>,
        @SerialName("app_id") val appId: String
    )

    @Serializable
    private class Components(val components: List<Component>)

    @Serializable
    private class Component(val id: String, val payload: BloksScreen)

    /** A screen of Meta's, as debug builds keep it. */
    @Serializable
    private class Kept(val params: Map<String, String>, val type: Int, val bundle: String)

    @Serializable
    private class Variables(val params: Params, @SerialName("bk_context") val context: BloksContext)

    /** [params] is the Display's own params, a JSON object as text. */
    @Serializable
    private class Params(
        @SerialName("app_id") val appId: String,
        val params: String,
        @SerialName("bloks_versioning_id") val versioningId: String,
        @SerialName("is_prebundled") val prebundled: Boolean?,
    )

    @Serializable
    private class BloksContext(
        @SerialName("pixel_ratio") @Serializable(PlainDouble::class) val pixelRatio: Double,
        @SerialName("bloks_version") val version: String,
        @SerialName("theme_params") val themes: List<Theme>,
    )

    @Serializable
    private class Theme(
        @SerialName("design_system_name") val designSystem: String,
        val value: List<String>
    )

    private suspend fun fetch(r: Request, q: Query): String {
        val variables = Variables(
            Params(
                r.message.bloksAppID,
                VisorJson.encodeToString(r.message.paramsMap),
                r.device.bloksVersioningID,
                true.takeIf { r.message.isPrebundledRefresh }),
            BloksContext(
                r.device.screenPixelRatio,
                r.device.bloksVersioningID,
                listOf(Theme(r.device.theme.designSystemName, r.device.theme.themeValueList))
            ),
        )
        val data =
            MetaAnswer.data(login.get().graphql(q.name, q.doc, VisorJson.encodeToString(variables)))
        // data.<the query's field>.<the bundle>: the first string under the first object, whatever Meta names them.
        val root = data.values.firstNotNullOfOrNull { it as? JsonObject }
            ?: error("no answer in the reply")
        return root.values.firstNotNullOfOrNull { v ->
            (v as? JsonPrimitive)?.takeIf {
                it.isString && it.content.startsWith(
                    "{"
                )
            }
        }?.content
            ?: error("no bundle in the reply")
    }

    /** The Briefing's params: the [type] its card was preloaded with, or what was [clicked] in an app's card. */
    @Serializable
    private class BriefingParams(
        @SerialName("data_type") @Serializable(LooseString::class) val type: String = "",
        @SerialName("server_params") @Serializable(LooseClicked::class) val clicked: Clicked = Clicked(),
    )

    @Serializable
    private class Clicked(
        @Serializable(LooseString::class) val card: String = "",
        @Serializable(LooseString::class) val id: String = ""
    )

    private object LooseClicked : LooseObject<Clicked>(Clicked.serializer())

    private class Query(val name: String, val doc: String, val answer: Int)

    private class Request(val message: BloksAsyncComponentQueryRequest) {
        val device get() = message.deviceContext

        /** What the Briefing asks with, if it is the Briefing. */
        val briefing: BriefingParams? = message.paramsMap["params"]?.let {
            runCatching {
                VisorJson.decodeFromString<BriefingParams>(it)
            }.getOrNull()
        }
    }

    companion object {
        const val SVC = 43
        private val QUERIES = mapOf(
            9 to Query("CompanionBloksComponentQuery", "37274295535564761374285150560", 10),
            11 to Query("CompanionBloksAsyncActionQuery", "35737516989272377596036696859", 12),
        )
        private const val INTERNAL_ERROR = 0xC004
        private const val DETAIL_QUERY = "GlanceablesDetailQuery"

        private const val TAKE_LAST = 18231

        // The answer to a card click: an action that does nothing more, so the Briefing runs the click's own callback.
        // Not seen on the glasses yet: if the Display cannot read it, the click still reached the app.
        private val DONE = VisorJson.encodeToString(
            BloksScreen(
                BloksPayload(
                    data = JsonArray(emptyList()),
                    ft = JsonObject(emptyMap()),
                    action = "\t(${TAKE_LAST.toString(36)} 1)"
                )
            ),
        )
    }
}

/** What Meta's GraphQL answers a query with: its data, or why not. */
@Serializable
internal class MetaAnswer(
    private val data: JsonObject? = null,
    @Serializable(LooseList::class) private val errors: List<Problem>? = null,
    @Serializable(LooseProblem::class) private val error: Problem? = null,
) {
    @Serializable
    class Problem(@Serializable(LooseString::class) val message: String? = null)

    private object LooseProblem : LooseObject<Problem>(Problem.serializer())

    companion object {
        /** The data of [answer]; throws with Meta's own words where it refused. */
        fun data(answer: String): JsonObject {
            val json = VisorJson.decodeFromString<MetaAnswer>(answer)
            json.errors?.let { error(it.firstOrNull()?.message ?: "Meta refused it") }
            return json.data ?: error(json.error?.message ?: answer.take(300))
        }
    }
}
