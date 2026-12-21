package com.macedonga.visor.data.features

import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.DefaultGlassesConfigRepository
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.settings.ConfigWrite
import com.macedonga.visor.domain.model.settings.GLASSES_CAMERA_KEYS
import com.macedonga.visor.domain.model.settings.McValue
import com.macedonga.visor.domain.model.settings.SettingKind
import com.macedonga.visor.domain.model.settings.same
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Meta's server switch for landscape capture, which the older landscape path needs with landscape_mode_enabled. */
private const val LANDSCAPE_FLAG = "mwa_ios_landscape_mode.enabled"

private const val LANDSCAPE_MODE = "landscape_mode_enabled"
// What the camera follows and marks each capture with: 1 landscape, 0 portrait.
private const val ASPECT = "capture_aspect_ratio"
private const val READ_MS = 5 * 60_000L

/** Visor's "Use the camera" is the one switch: whenever it changes, and after every read, the glasses' two follow it. */
class CameraKeeper @Inject constructor(
    private val settings: DefaultGlassesSettingsRepository,
    private val store: DefaultAssistantConfigRepository,
    private val log: DefaultEventLogRepository,
) : SessionWatcher {
    override fun start(scope: CoroutineScope) {
    scope.launch {
        var lastVision: Boolean? = null
        combine(
            store.config.map { it.vision }.distinctUntilChanged(),
            settings.state.map { it.readAt }.distinctUntilChanged(),
        ) { vision, readAt -> vision to readAt }.collect { (vision, readAt) ->
            if (readAt == null) return@collect
            val flipped = vision != lastVision
            lastVision = vision
            val state = settings.state.value
            val want = vision.toString()
            // After a read, not one on its way or one the glasses kept; a flip of the switch writes again.
            val due = GLASSES_CAMERA_KEYS.filter { it !in state.pending && (flipped || it !in state.kept) && !(settings.catalogue[it]?.kind).same(settings.value(it), want) }
            if (due.count { settings.write(it, want) } > 0) log.add("Camera: the glasses' own camera use follows Visor's switch, ${if (vision) "on" else "off"}")
        }
    }
    }
}

/** Keeps landscape_mode_enabled and Meta's landscape flag, which Meta's server turns off, in line with capture_aspect_ratio. */
class LandscapeKeeper @Inject constructor(
    private val connection: DefaultGlassesRepository,
    private val settings: DefaultGlassesSettingsRepository,
    private val config: DefaultGlassesConfigRepository,
    private val log: DefaultEventLogRepository,
) : SessionWatcher {
    override fun start(scope: CoroutineScope) {
    scope.launch {
        combine(
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged(),
            settings.state.map { s ->
                // Unknown until the first read; never stored, the camera takes portrait.
                if (s.readAt == null) null else SettingKind.INT.same(s.pending[ASPECT] ?: s.stored[ASPECT] ?: settings.catalogue[ASPECT]?.default, "1")
            }.distinctUntilChanged(),
        ) { ready, on -> on.takeIf { ready } }.collectLatest { on ->
            on ?: return@collectLatest
            val legacy = settings.state.value.pending[LANDSCAPE_MODE] ?: settings.value(LANDSCAPE_MODE)
            if (!SettingKind.BOOL.same(legacy, on.toString()) && settings.write(LANDSCAPE_MODE, on.toString())) {
                log.add("Camera: landscape mode follows Media orientation, ${if (on) "on" else "off"}")
            }
            if (!on) return@collectLatest
            if (!config.readOnce(READ_MS) { log.add("Camera: reading the glasses' configuration for landscape") }) return@collectLatest
            val state = config.state.first { it.busy == null }
            if (LANDSCAPE_FLAG !in state.params || state.isOn(LANDSCAPE_FLAG)) return@collectLatest
            log.add("Camera: turning on Meta's landscape switch")
            log.add(
                when (val sent = config.send(mapOf(LANDSCAPE_FLAG to McValue.Bool(true)))) {
                    ConfigWrite.Sent -> "Camera: Meta's landscape switch is on; it applies once the glasses restart"
                    is ConfigWrite.Failed -> "Camera: Meta's landscape switch did not go: ${sent.why}"
                }
            )
        }
    }
    }
}

/** Whether a video this size was steadied on the glasses: one of their two-stage EIS output sizes. */
fun DefaultGlassesSettingsRepository.steadiedOnGlasses(): (Int, Int) -> Boolean = { w, h ->
    listOf("", "_3k", "_60fps").any { suffix ->
        val ow = this@steadiedOnGlasses.value("two_stage_eis_output_width$suffix")?.trim()?.toIntOrNull()
        val oh = this@steadiedOnGlasses.value("two_stage_eis_output_height$suffix")?.trim()?.toIntOrNull()
        ow != null && oh != null && minOf(w, h) == minOf(ow, oh) && maxOf(w, h) == maxOf(ow, oh)
    }
}
