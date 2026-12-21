package com.macedonga.visor.data.maps

import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.http.fetchText
import com.macedonga.visor.data.http.send
import com.macedonga.visor.data.http.text
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.phone.PhonePosition
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.PlaceSearchRequest
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.PlaceSearchResult
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.address
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.geoCoordinate
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.placeSearchResponse
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.placeSearchResult
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.placeSearchWalkingInfo
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseLong
import com.macedonga.visor.domain.util.LooseObject
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import io.ktor.client.HttpClient
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonArray

/** svc55072, place search: Nominatim places around the phone, nearest first; a prewarm gets none at once and fills the cache. */
@Singleton
class PlaceSearch @Inject constructor(
    private val position: PhonePosition,
    private val requests: DefaultRequestLogRepository,
    private val log: DefaultEventLogRepository,
    private val http: HttpClient,
    scopes: CoroutineScopes,
) : Responder {
    private val scope = scopes.io("Place search") { log.add("Place search: failed: $it") }

    // Nominatim allows one request a second, and the glasses send their prewarms together.
    private val nominatim = Mutex()
    private var lastAsked = 0L
    private val cache = object : LinkedHashMap<String, Cached>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>) =
            size > CACHE_SIZE
    }

    private class Cached(val at: Long, val places: Deferred<List<Place>>)

    private class Place(
        val id: String,
        val name: String,
        val at: LatLng,
        val street: String,
        val city: String,
        val postcode: String,
        val country: String,
        val category: String,
        val phone: String,
    )

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed) return
        val reply = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_SEARCH, MT_SEARCH_REQUEST -> {
                val req = runCatching { PlaceSearchRequest.parseFrom(message.payload) }.getOrNull()
                    ?: return
                val query = req.query.trim()
                val radius = req.radiusInMeters.takeIf { it > 0f }?.toDouble() ?: DEFAULT_RADIUS_M
                if (req.prewarm) {
                    connection.send(
                        reply,
                        placeSearchResponse { resultValue = RESULT_SUCCESS }.toByteArray(),
                        messageType = MT_SEARCH_RESPONSE
                    )
                    scope.launch { places(query, radius, here()) }
                    return
                }
                scope.launch {
                    connection.send(
                        reply,
                        answer(query, radius),
                        messageType = MT_SEARCH_RESPONSE
                    )
                }
            }

            MT_MEDIA_REQUEST -> connection.send(
                reply,
                ByteArray(0),
                messageType = MT_MEDIA_RESPONSE
            )
        }
    }

    private suspend fun here(): LatLng? = position.current() ?: position.fresh()

    private suspend fun answer(query: String, radius: Double): ByteArray {
        val logId = requests.start("place://$query", GlassesRequest.FROM_MAPS)
        val here = here()
        val found = try {
            places(query, radius, here)
        } catch (e: Exception) {
            val code = if (e is IOException) ERROR_NETWORK else ERROR_INTERNAL
            requests.finish(logId, e.message ?: "search failed", failed = true)
            log.add("Place search: \"$query\" failed: ${e.message ?: e}")
            return error(e.message ?: "Search failed", code)
        }
        requests.finish(logId, "${found.size} places", failed = false)
        log.add("Place search: \"$query\", ${found.size} places" + if (here == null) ", without the phone's position" else "")
        return placeSearchResponse {
            resultValue = RESULT_SUCCESS
            places += found.map { result(it, here) }
        }.toByteArray()
    }

    /** Shared with the same search near the same spot from the last five minutes, finished or still running. */
    private suspend fun places(query: String, radius: Double, here: LatLng?): List<Place> {
        if (query.isEmpty()) return emptyList()
        val key = query.lowercase(Locale.ROOT) + "@" + (here?.let {
            "%.3f,%.3f".format(
                Locale.ROOT,
                it.lat,
                it.lng
            )
        } ?: "")
        val now = System.currentTimeMillis()
        val work = synchronized(cache) {
            cache[key]?.takeIf { now - it.at < CACHE_MS }?.places ?: scope.async {
                searchNear(
                    query,
                    radius,
                    here
                )
            }.also { d ->
                cache[key] = Cached(now, d)
                // A failed search is not kept.
                d.invokeOnCompletion { e ->
                    if (e != null) synchronized(cache) {
                        if (cache[key]?.places === d) cache.remove(
                            key
                        )
                    }
                }
            }
        }
        return work.await()
    }

    private suspend fun searchNear(query: String, radius: Double, here: LatLng?): List<Place> =
        if (here == null) {
            search(query, null, bounded = false)
        } else {
            // Nominatim ranks by importance, not distance: a wide box gives the city's best known, so the box grows only
            // until the list is full. A name farther than the radius is still found, the nearest first.
            val near = LinkedHashMap<String, Place>()
            for (r in NEAR_M.filter { it < radius } + radius) {
                search(query, box(here, r), bounded = true).forEach { near.putIfAbsent(it.id, it) }
                if (near.size >= MAX_RESULTS) break
            }
            near.values.ifEmpty { search(query, box(here, radius), bounded = false) }
                .sortedBy { here.distanceTo(it.at) }
                .take(MAX_RESULTS)
        }

    /** The viewbox Nominatim takes: west, north, east, south. */
    private fun box(here: LatLng, radius: Double): String {
        val r = radius.coerceIn(MIN_RADIUS_M, MAX_RADIUS_M)
        val dLat = r / METRES_PER_DEGREE
        val dLng = r / (METRES_PER_DEGREE * cos(Math.toRadians(here.lat)).coerceAtLeast(MIN_COS))
        return listOf(
            here.lng - dLng,
            here.lat + dLat,
            here.lng + dLng,
            here.lat - dLat
        ).joinToString(",") { "%.5f".format(Locale.ROOT, it) }
    }

    private suspend fun search(query: String, viewbox: String?, bounded: Boolean): List<Place> =
        nominatim.withLock {
            val wait = lastAsked + SPACING_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            val url = StringBuilder(NOMINATIM)
                .append("?format=jsonv2&addressdetails=1&extratags=1&limit=").append(MAX_RESULTS)
                .append("&accept-language=").append(Locale.getDefault().toLanguageTag())
                .append("&q=").append(URLEncoder.encode(query, "UTF-8"))
            if (viewbox != null) url.append("&viewbox=").append(viewbox)
                .append(if (bounded) "&bounded=1" else "")
            try {
                val results =
                    VisorJson.parseToJsonElement(http.fetchText(url.toString(), TIMEOUT_MS, NOMINATIM_AGENT)).jsonArray
                VisorJson.decodeFromJsonElement(LooseList(Found.serializer()), results)
                    .mapNotNull { place(it) }
            } finally {
                lastAsked = System.currentTimeMillis()
            }
        }

    /** A place as Nominatim gives it. */
    @Serializable
    private class Found(
        @SerialName("osm_type") @Serializable(LooseString::class) val osmType: String = "",
        @SerialName("osm_id") @Serializable(LooseLong::class) val osmId: Long = 0,
        @Serializable(LooseString::class) val name: String = "",
        @SerialName("display_name") @Serializable(LooseString::class) val displayName: String = "",
        @Serializable(LooseString::class) val lat: String = "",
        @Serializable(LooseString::class) val lon: String = "",
        @Serializable(LooseString::class) val category: String = "",
        @Serializable(LooseString::class) val type: String = "",
        @Serializable(LooseAddress::class) val address: Address = Address(),
        @SerialName("extratags") @Serializable(LooseExtra::class) val extra: Extra = Extra(),
    )

    @Serializable
    private class Address(
        @Serializable(LooseString::class) val road: String = "",
        @SerialName("house_number") @Serializable(LooseString::class) val houseNumber: String = "",
        @Serializable(LooseString::class) val city: String = "",
        @Serializable(LooseString::class) val town: String = "",
        @Serializable(LooseString::class) val village: String = "",
        @Serializable(LooseString::class) val suburb: String = "",
        @Serializable(LooseString::class) val postcode: String = "",
        @Serializable(LooseString::class) val country: String = "",
    )

    @Serializable
    private class Extra(
        @Serializable(LooseString::class) val phone: String = "",
        @SerialName("contact:phone") @Serializable(LooseString::class) val contactPhone: String = "",
    )

    private object LooseAddress : LooseObject<Address>(Address.serializer())
    private object LooseExtra : LooseObject<Extra>(Extra.serializer())

    private fun place(o: Found): Place? {
        val a = o.address
        val street = listOf(a.road, a.houseNumber).filter { it.isNotBlank() }.joinToString(" ")
        val name = o.name.ifBlank { street }.ifBlank { o.displayName.substringBefore(',') }
            .ifBlank { return null }
        val lat = o.lat.toDoubleOrNull() ?: return null
        val lng = o.lon.toDoubleOrNull() ?: return null
        return Place(
            id = "osm:${o.osmType}/${o.osmId}",
            name = name,
            at = LatLng(lat, lng),
            street = street,
            city = listOf(a.city, a.town, a.village, a.suburb).firstOrNull { it.isNotBlank() }
                .orEmpty(),
            postcode = a.postcode,
            country = a.country,
            category = o.type.takeIf { o.category in KIND_KEYS }?.let(::label).orEmpty(),
            phone = o.extra.phone.ifBlank { o.extra.contactPhone },
        )
    }

    private fun result(p: Place, here: LatLng?): PlaceSearchResult = placeSearchResult {
        id = p.id
        title = p.name
        address = address {
            if (p.street.isNotBlank()) streetAddress = p.street
            if (p.city.isNotBlank()) city = p.city
            if (p.country.isNotBlank()) country = p.country
            if (p.postcode.isNotBlank()) postalCode = p.postcode
        }
        location = geoCoordinate {
            lat = p.at.lat
            lng = p.at.lng
        }
        if (p.category.isNotEmpty()) category = p.category
        if (here != null) walkingInfo = placeSearchWalkingInfo {
            val distance = here.distanceTo(p.at)
            distanceInMeters = distance.roundToInt()
            durationInSeconds = (distance / WALK_MPS).roundToInt()
        }
        if (p.phone.isNotEmpty()) phoneNumber = p.phone
    }

    private fun error(text: String, code: Int): ByteArray =
        placeSearchResponse {
            resultValue = RESULT_ERROR; error = text; errorCodeValue = code
        }.toByteArray()

    companion object {
        const val SVC = 55072
        private const val MT_SEARCH = 0
        private const val MT_SEARCH_REQUEST = 1
        private const val MT_SEARCH_RESPONSE = 2
        private const val MT_MEDIA_REQUEST = 3
        private const val MT_MEDIA_RESPONSE = 4
        private const val RESULT_SUCCESS = 0
        private const val RESULT_ERROR = 1
        private const val ERROR_INTERNAL = 0
        private const val ERROR_NETWORK = 1
        private const val NOMINATIM = "https://nominatim.openstreetmap.org/search"
        private const val SPACING_MS = 1_100L
        private const val DEFAULT_RADIUS_M = 1_500.0
        private const val MIN_RADIUS_M = 300.0
        private const val MAX_RADIUS_M = 20_000.0
        private val NEAR_M = listOf(1_000.0, 4_000.0)
        private const val MIN_COS = 0.01
        private const val MAX_RESULTS = 10
        private const val CACHE_MS = 5 * 60_000L
        private const val CACHE_SIZE = 10
        private const val TIMEOUT_MS = 12_000L
        private const val WALK_MPS = 1.3

        // The kinds of place whose type is worth showing as the place's category.
        private val KIND_KEYS = setOf("amenity", "shop", "tourism", "leisure", "historic")

        private fun label(value: String): String =
            value.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}
