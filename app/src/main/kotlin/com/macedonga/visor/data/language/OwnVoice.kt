package com.macedonga.visor.data.language

import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.domain.model.assistant.TtsPath
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.model.settings.VOICE_KEY
import com.macedonga.visor.domain.model.settings.isPhoneVoice
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Meta's switch for its session ("SCI") assistant path, on for English. There the glasses never speak Visor's text. */
const val SESSION_PATH_FLAG = "wearables_ai_phone_call.session_centric_air_infra"

/** How long the glasses wait for an answer before they speak their own error; 20 s from the factory. */
const val PROCESSING_TIMEOUT = "assistant_on_sn.default_processing_timeout_s"

private const val CAPTION_VOICE = "live_caption_voice_id"

/** Keeps the answer timeout chosen in the app and, for answers in the glasses' own voice, Meta's session flag off. */
class AssistantConfigKeeper @Inject constructor(
    private val connection: DefaultGlassesRepository,
    private val config: DefaultGlassesConfigRepository,
    private val settings: DefaultGlassesSettingsRepository,
    private val store: DefaultAssistantConfigRepository,
    private val log: DefaultEventLogRepository,
) : SessionWatcher {
    override fun start(scope: CoroutineScope) {
    scope.launch {
        combine(
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged(),
            store.config.map {
                Triple(
                    it.enabled,
                    it.tts == TtsPath.GLASSES,
                    it.answerWaitSeconds.toLong()
                )
            }.distinctUntilChanged(),
            // A phone language has no glasses voice to keep. Settings come in on connect, well inside the settle below.
            settings.state.map { settings.value(VOICE_KEY).isPhoneVoice() }.distinctUntilChanged(),
        ) { ready, wanted, partner ->
            Triple(wanted.first, wanted.second && !partner, wanted.third).takeIf { ready }
        }.collectLatest { wanted ->
            val (enabled, own, wait) = wanted ?: return@collectLatest
            if (!(enabled || own)) return@collectLatest
            // Let the link settle first.
            delay(SETTLE_MS)
            if (!config.readOnce(READ_MS) { log.add("Assistant: reading the glasses' configuration once") }) return@collectLatest
            val state = config.state.first { it.busy == null }
            val changes = buildMap<String, McValue> {
                if (enabled && PROCESSING_TIMEOUT in state.params && state.values[PROCESSING_TIMEOUT]?.long != wait) put(
                    PROCESSING_TIMEOUT,
                    McValue.Int64(wait)
                )
                if (own && SESSION_PATH_FLAG in state.params && state.isOn(SESSION_PATH_FLAG)) put(
                    SESSION_PATH_FLAG,
                    McValue.Bool(false)
                )
            }
            if (changes.isEmpty()) return@collectLatest
            if (PROCESSING_TIMEOUT in changes) log.add("Assistant: letting the glasses wait $wait s for an answer, not ${state.values[PROCESSING_TIMEOUT]?.text}")
            if (SESSION_PATH_FLAG in changes) log.add("Own voice: turning Meta's session path off, so the glasses speak answers in every language")
            config.apply(changes)
            val written = withTimeoutOrNull(WRITE_MS) {
                config.state.first { s -> s.busy == null && changes.all { (key, value) -> s.values[key] == value } }
            }
            if (written == null) return@collectLatest log.add("Assistant: the glasses did not take the change: ${config.state.value.note?.why.orEmpty()}")
            if (SESSION_PATH_FLAG !in changes) return@collectLatest
            log.add(if (settings.restartGlassesAssistant()) "Own voice: restarting the glasses' assistant to apply it" else "Own voice: restart the glasses to apply it")
        }
    }
    }
}

/**
 * Restart only the glasses' assistant, which reads MobileConfig afresh when it starts. It exits on any change of
 * live_caption_voice_id, so that voice goes to another value and straight back.
 */
suspend fun DefaultGlassesSettingsRepository.restartGlassesAssistant(): Boolean {
    // The value to put back must be the glasses' own, so read them first if this run has not.
    if (CAPTION_VOICE !in this.state.value.stored) {
        this.read()
        withTimeoutOrNull(SETTINGS_MS) { this@restartGlassesAssistant.state.first { CAPTION_VOICE in it.stored } }
            ?: return false
    }
    val was = this.state.value.stored[CAPTION_VOICE].orEmpty()
    val other = if (was == "en_US.mai_03") "en_US.mai_01" else "en_US.mai_03"
    if (!this.writeQuietly(CAPTION_VOICE, other)) return false
    delay(1_500)
    return this.writeQuietly(CAPTION_VOICE, was)
}

private const val SETTLE_MS = 20_000L
private const val READ_MS = 5 * 60_000L
private const val WRITE_MS = 2 * 60_000L
private const val SETTINGS_MS = 20_000L
