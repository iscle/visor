package com.macedonga.visor.data.pairs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.http.send
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.FrameStyle
import com.macedonga.visor.domain.model.glasses.FrameStyleFailure
import com.macedonga.visor.domain.model.glasses.LENS_NAMES
import com.macedonga.visor.domain.model.glasses.LookState
import com.macedonga.visor.domain.repository.glasses.FrameStyleRepository
import com.macedonga.visor.domain.util.LooseMap
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsBytes
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** Each pair's look from Meta's records, asked for once and kept; a failure is tried again, no record a day later. */
@Singleton
class DefaultFrameStyleRepository @Inject constructor(
    @ApplicationContext private val appContext: Context,
    connection: DefaultGlassesRepository,
    private val login: DefaultLoginRepository,
    stores: Stores,
    private val log: DefaultEventLogRepository,
    private val http: HttpClient,
    private val meta: MetaPairs,
    scopes: CoroutineScopes,
) : FrameStyleRepository<Bitmap> {
    private val saved = stores.part(Shelf.PAIRS, "looks", Known())
    private val scope = scopes.io("Looks")
    private val lock = Mutex()
    private var serial: String? = null
    private val _look = MutableStateFlow<LookState>(LookState.Unasked)

    override val look: StateFlow<LookState> = _look.asStateFlow()

    private val _all =
        MutableStateFlow(saved.value.looks.mapValues { (serial, look) -> applied(serial, look) })

    override val all: StateFlow<Map<String, FrameStyle>> = _all.asStateFlow()

    init {
        scope.launch {
            combine(
                connection.pairSerial,
                connection.state.map { it.buildInfo?.serial }.distinctUntilChanged(),
                login.status
            ) { pair, told, _ -> pair ?: told }
                .collect { serial -> if (serial != null) ensure(serial, force = false) }
        }
    }

    override fun lensChoice(serial: String): String? = saved.value.lenses[serial]

    override fun setLens(serial: String, lens: String?) {
        saved.update { it.copy(lenses = if (lens == null) it.lenses - serial else it.lenses + (serial to lens)) }
        val meta = saved.value.looks[serial] ?: return
        val look = applied(serial, meta)
        _all.value = _all.value + (serial to look)
        if (this.serial == serial) _look.value = LookState.Known(look)
    }

    /** Meta's [look] with the lenses the person chose for [serial], if any. */
    private fun applied(serial: String, look: FrameStyle): FrameStyle {
        val lens = lensChoice(serial) ?: return look
        val name = LENS_NAMES[lens]?.let(appContext::getString) ?: lens
        return look.copy(lens = lens, lensName = name)
    }

    override fun retry() {
        val serial = serial ?: return
        scope.launch { ensure(serial, force = true) }
    }

    private val _pictures = MutableStateFlow<Map<String, Bitmap>>(emptyMap())

    override val pictures: StateFlow<Map<String, Bitmap>> = _pictures.asStateFlow()
    private val picturing = Mutex()
    private val askedPictures = mutableSetOf<String>()

    /** Ask Meta once per launch for the pictures of [serials]; a failed query is asked again. */
    fun wantPictures(serials: List<String>) {
        scope.launch {
            picturing.withLock {
                val missing = serials.filter { it !in _pictures.value && it !in askedPictures }
                if (missing.isEmpty() || !login.source.hasCachedLogin) return@withLock
                val where =
                    runSuspendCatching { login.source.withToken { meta.pictures(it, missing) } }
                        .onFailure { log.add("Pictures: ${it.message}") }.getOrNull()
                        ?: return@withLock
                askedPictures += missing
                log.add("Pictures: Meta has ${where.size} of ${missing.size}")
                for ((serial, picture) in where) {
                    // The app is dark: the picture made for a dark background.
                    val bitmap = runSuspendCatching { download(picture.dark ?: picture.light) }.onFailure {
                        log.add("Pictures: $serial: ${it.message}")
                    }.getOrNull()
                    if (bitmap != null) _pictures.value = _pictures.value + (serial to bitmap)
                }
            }
        }
    }

    private suspend fun download(url: String): Bitmap {
        val answer = http.send(url, 20_000, 20_000)
        if (answer.status.value >= 400) throw IOException("HTTP ${answer.status.value}")
        val bytes = answer.bodyAsBytes()
        return checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "not an image" }
    }

    /** Debug builds: a demo pair's look and Meta's picture at [picture], in memory only; a null look takes them away. */
    fun demo(serial: String, look: FrameStyle?, picture: String?) {
        if (look == null) {
            _all.value = _all.value - serial
            _pictures.value = _pictures.value - serial
            return
        }
        _all.value = _all.value + (serial to look)
        picture ?: return
        scope.launch {
            runSuspendCatching { download(picture) }.onSuccess {
                _pictures.value = _pictures.value + (serial to it)
            }
                .onFailure { log.add("Pictures: demo: ${it.message}") }
        }
    }

    /** Ask for another pair's look, if it is not known yet; the current pair's stays as it is. */
    fun want(serial: String) {
        if (serial in _all.value) return
        scope.launch { lock.withLock { fetch(serial, force = false) } }
    }

    private suspend fun ensure(serial: String, force: Boolean) = lock.withLock {
        this.serial = serial
        val kept = _all.value[serial]
        if (kept != null) {
            _look.value = LookState.Known(kept)
            return@withLock
        }
        _look.value = LookState.Asking
        val got = fetch(serial, force)
        // The pair may have changed while Meta answered.
        if (this.serial == serial) _look.value = got
    }

    /** [serial]'s look from Meta, or why there is none. */
    private suspend fun fetch(serial: String, force: Boolean): LookState {
        if (!login.source.hasCachedLogin) return LookState.Failed(FrameStyleFailure.LOGGED_OUT)
        val now = System.currentTimeMillis()
        if (!force && now - (saved.value.noRecord[serial]
                ?: 0) < RETRY_MS
        ) return LookState.Failed(FrameStyleFailure.NO_RECORD)
        // Only language and country: Android adds the regional preferences to the default locale's name.
        val locale = Locale.getDefault()
            .let { if (it.country.isEmpty()) "en_US" else "${it.language}_${it.country}" }
        return runSuspendCatching { login.source.withToken { meta.look(it, serial, locale) } }.fold(
            onSuccess = { look ->
                if (look == null) {
                    log.add("Look: Meta has no record of $serial")
                    saved.update { it.copy(noRecord = it.noRecord + (serial to now)) }
                    LookState.Failed(FrameStyleFailure.NO_RECORD)
                } else {
                    log.add("Look: ${look.style} ${look.color} ${look.lens}")
                    saved.update { it.copy(looks = it.looks + (serial to look)) }
                    val shown = applied(serial, look)
                    _all.value = _all.value + (serial to shown)
                    LookState.Known(shown)
                }
            },
            onFailure = {
                log.add("Look: ${it.message}")
                LookState.Failed(FrameStyleFailure.FAILED)
            },
        )
    }

    /** By serial: what Meta said, the lenses the person chose instead, and when Meta last had no record. */
    @Serializable
    private data class Known(
        @Serializable(LooseMap::class) val looks: Map<String, FrameStyle> = emptyMap(),
        val lenses: Map<String, String> = emptyMap(),
        val noRecord: Map<String, Long> = emptyMap(),
    )

    companion object {
        private const val RETRY_MS = 24 * 60 * 60 * 1000L
    }
}
