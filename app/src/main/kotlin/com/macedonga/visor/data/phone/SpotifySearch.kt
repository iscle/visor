package com.macedonga.visor.data.phone

import android.net.Uri
import android.util.Base64
import com.macedonga.visor.data.http.call
import com.macedonga.visor.data.http.read
import com.macedonga.visor.data.http.text
import com.macedonga.visor.data.http.within
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.account.SpotifyTrack
import com.macedonga.visor.domain.repository.account.SpotifyRepository
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseLong
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient

/** Finds a track through Spotify's Web API with the wearer's own app's Client ID and secret; no user login. */
@Singleton
class SpotifySearch @Inject constructor(stores: Stores, private val http: OkHttpClient, @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher) :
    SpotifyRepository {
    private val saved = stores.part(Shelf.SECRETS, "spotify", App())

    @Volatile
    private var token: String? = null
    @Volatile
    private var tokenUntil = 0L

    override var clientId: String
        get() = saved.value.id
        set(value) {
            saved.update { it.copy(id = value.trim()) }
            token = null
        }

    override var clientSecret: String
        get() = saved.value.secret
        set(value) {
            saved.update { it.copy(secret = value.trim()) }
            token = null
        }

    val ready: Boolean get() = clientId.isNotEmpty() && clientSecret.isNotEmpty()

    /** The first track for [query], or null; why not goes to [note]. */
    suspend fun trackFor(query: String, note: (String) -> Unit): SpotifyTrack? =
        withContext(ioDispatcher) {
            runSuspendCatching {
                val answer = request(
                    "$SEARCH?q=${Uri.encode(query)}&type=track&limit=1",
                    "Bearer ${bearer()}"
                )
                val track = VisorJson.decodeFromString<Found>(answer).tracks.items.firstOrNull()
                if (track == null) {
                    note("Spotify has no track for \"$query\"")
                    null
                } else {
                    SpotifyTrack(
                        checkNotNull(track.uri) { "a track without its uri" },
                        checkNotNull(track.name) { "a track without its name" })
                }
            }.onFailure { note("Spotify search failed: ${it.message}") }.getOrNull()
        }

    /** The wearer's own app at Spotify. */
    @Serializable
    private data class App(val id: String = "", val secret: String = "")

    @Serializable
    private class Found(val tracks: Tracks)

    @Serializable
    private class Tracks(@Serializable(LooseList::class) val items: List<Track> = emptyList())

    @Serializable
    private class Track(
        @Serializable(LooseString::class) val uri: String? = null,
        @Serializable(LooseString::class) val name: String? = null
    )

    /** [seconds] is how long the token lasts, as text: one that does not read is an hour, as none is. */
    @Serializable
    private class Login(
        @SerialName("access_token") @Serializable(LooseString::class) val token: String? = null,
        @SerialName("expires_in") @Serializable(LooseString::class) val seconds: String = "",
    )

    /** A token for the credentials, kept until it nearly expires. */
    private suspend fun bearer(): String {
        token?.let { if (System.currentTimeMillis() < tokenUntil) return it }
        val basic = Base64.encodeToString("$clientId:$clientSecret".toByteArray(), Base64.NO_WRAP)
        val login = VisorJson.decodeFromString<Login>(
            request(
                TOKEN,
                "Basic $basic",
                "grant_type=client_credentials"
            )
        )
        val fresh = checkNotNull(login.token) { "No value for access_token" }
        tokenUntil = System.currentTimeMillis() + (LooseLong.read(login.seconds)
            ?: 3600) * 1000 - EXPIRY_MARGIN_MS
        token = fresh
        return fresh
    }

    private suspend fun request(url: String, auth: String, form: String? = null): String {
        val (code, text) = http.within(TIMEOUT_MS, TIMEOUT_MS).call(url, mapOf("Authorization" to auth), form?.toByteArray())
            .read { it.code to it.text() }
        if (code !in 200..299) error("answered $code: ${text.take(200)}")
        return text
    }

    private companion object {
        const val TOKEN = "https://accounts.spotify.com/api/token"
        const val SEARCH = "https://api.spotify.com/v1/search"
        const val TIMEOUT_MS = 8_000L
        const val EXPIRY_MARGIN_MS = 60_000L
    }
}
