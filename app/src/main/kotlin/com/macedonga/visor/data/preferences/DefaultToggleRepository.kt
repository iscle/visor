package com.macedonga.visor.data.preferences

import com.macedonga.visor.R
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.live.DefaultLiveSettingsRepository
import com.macedonga.visor.data.notifications.DefaultNotifyChoiceRepository
import com.macedonga.visor.data.pairs.DefaultLastSeenRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.TtsPath
import com.macedonga.visor.domain.model.settings.Topic
import com.macedonga.visor.domain.model.settings.VisorToggle
import com.macedonga.visor.domain.repository.settings.ToggleRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable

/** Whether the phone steadies the videos the glasses did not: the user's choice, else on for Gen 2 and while the product is unknown. */
@Singleton
class PhoneSteady @Inject constructor(
    stores: Stores,
    settings: DefaultGlassesSettingsRepository,
    lastSeen: DefaultLastSeenRepository,
    connection: DefaultGlassesRepository,
    scopes: CoroutineScopes,
) {
    private val choice = stores.part(Shelf.SETTINGS, "steady", Steady())
    private val scope = scopes.default("PhoneSteady")

    // The pair's product as last heard, until the glasses connect and say it themselves.
    val on: StateFlow<Boolean> = combine(choice.state, settings.state, lastSeen.seen, connection.pairSerial) { c, s, seen, pair -> resolve(c.on, s.product ?: seen[pair]?.product) }
        .stateIn(scope, SharingStarted.Eagerly, resolve(choice.value.on, settings.state.value.product ?: lastSeen.seen.value[connection.pairSerial.value]?.product))

    fun set(on: Boolean) = choice.update { Steady(on) }

    /** Null until the person chooses. */
    @Serializable
    private class Steady(val on: Boolean? = null)

    private companion object {
        // 266 is the Ray-Ban Meta Gen 2, the one the phone stabilizer was calibrated on.
        fun resolve(choice: Boolean?, product: Int?) = choice ?: (product == null || product == 266)
    }
}

/** Whether imported captures stay on the glasses; off by default, as the Meta app deletes them (#153). */
@Singleton
class KeepOnGlasses @Inject constructor(stores: Stores) {
    private val saved = stores.part(Shelf.SETTINGS, "keep_on_glasses", false)
    val on: StateFlow<Boolean> get() = saved.state

    fun set(on: Boolean) = saved.update { on }
}

/** Whether the assistant's calls and texts wait for a tap on the Display first; off by default (#106). */
@Singleton
class ConfirmOnDisplay @Inject constructor(stores: Stores) {
    private val saved = stores.part(Shelf.SETTINGS, "confirm_on_display", false)
    val on: StateFlow<Boolean> get() = saved.state

    fun set(on: Boolean) = saved.update { on }
}

/** Whether the Display shows the calendar and the weather as cards when the assistant reads them (#106). */
@Singleton
class CardsOnDisplay @Inject constructor(stores: Stores) {
    private val saved = stores.part(Shelf.SETTINGS, "cards_on_display", false)
    val on: StateFlow<Boolean> get() = saved.state

    fun set(on: Boolean) = saved.update { on }
}

/** Whether media and the Live view try Wi-Fi Aware before Wi-Fi Direct; experimental, so off by default. */
@Singleton
class WifiAwareChoice @Inject constructor(stores: Stores) {
    private val saved = stores.part(Shelf.SETTINGS, "wifi_aware", false)
    val on: StateFlow<Boolean> get() = saved.state

    fun set(on: Boolean) = saved.update { on }
}

/** Visor's own switches, the ones that live on the phone and work with the glasses away. */
@Singleton
class DefaultToggleRepository @Inject constructor(
    notify: DefaultNotifyChoiceRepository,
    assistant: DefaultAssistantConfigRepository,
    live: DefaultLiveSettingsRepository,
    steady: PhoneSteady,
    keep: KeepOnGlasses,
    confirm: ConfirmOnDisplay,
    cards: CardsOnDisplay,
    aware: WifiAwareChoice,
    scopes: CoroutineScopes,
) : ToggleRepository {
    private val scope = scopes.default("VisorToggles")

    private fun <A> StateFlow<A>.on(read: (A) -> Boolean): StateFlow<Boolean> = map(read).stateIn(scope, SharingStarted.Eagerly, read(value))

    override val all: List<VisorToggle> = listOf(
        VisorToggle("notifications", R.string.settings_notifications, R.string.settings_notifications_sub, Topic.NOTIFICATIONS, notify.enabled, notify::set),
        VisorToggle(
            "notifications_locked", R.string.settings_notifications_locked, R.string.settings_notifications_locked_sub, Topic.NOTIFICATIONS,
            notify.onlyLocked, notify::setOnlyLocked,
        ),
        VisorToggle(
            "assistant", R.string.ai_answer, R.string.ai_answer_sub, Topic.META_AI,
            assistant.config.on { it.enabled }, { on -> assistant.update { it.copy(enabled = on) } },
        ),
        VisorToggle(
            "audio_input", R.string.ai_audio_input, R.string.ai_audio_input_sub, Topic.META_AI,
            assistant.config.on { it.audioInput }, { on -> assistant.update { it.copy(audioInput = on) } },
        ),
        VisorToggle(
            "vision", R.string.ai_vision, R.string.ai_vision_sub, Topic.META_AI,
            assistant.config.on { it.vision }, { on -> assistant.update { it.copy(vision = on) } },
        ),
        VisorToggle(
            "always_photo", R.string.ai_always_photo, R.string.ai_always_photo_sub, Topic.META_AI,
            assistant.config.on { it.alwaysPhoto }, { on -> assistant.update { it.copy(alwaysPhoto = on) } },
        ),
        VisorToggle(
            "voice_photos", R.string.ai_voice_photos, R.string.ai_voice_photos_sub, Topic.META_AI,
            assistant.config.on { it.voicePhotos }, { on -> assistant.update { it.copy(voicePhotos = on) } },
        ),
        VisorToggle(
            "glasses_voice", R.string.ai_glasses_voice, R.string.ai_glasses_voice_sub, Topic.META_AI,
            assistant.config.on { it.tts == TtsPath.GLASSES },
            { on -> assistant.update { it.copy(tts = if (on) TtsPath.GLASSES else if (it.tts == TtsPath.GLASSES) TtsPath.PHONE else it.tts) } },
        ),
        VisorToggle(
            "quiet_actions", R.string.ai_quiet_actions, R.string.ai_quiet_actions_sub, Topic.META_AI,
            assistant.config.on { it.quietAfterActions }, { on -> assistant.update { it.copy(quietAfterActions = on) } },
        ),
        VisorToggle(
            "web", R.string.ai_web, R.string.ai_web_sub, Topic.META_AI,
            assistant.config.on { it.webSearch }, { on -> assistant.update { it.copy(webSearch = on) } },
        ),
        VisorToggle(
            "live_auto", R.string.live_auto_quality, R.string.live_auto_quality_sub, Topic.LIVE,
            live.settings.on { !it.manual }, { auto -> live.update { it.copy(manual = !auto) } },
        ),
        VisorToggle("phone_steady", R.string.phone_steady, R.string.phone_steady_sub, Topic.CAMERA, steady.on, steady::set),
        VisorToggle("keep_on_glasses", R.string.keep_on_glasses, R.string.keep_on_glasses_sub, Topic.PHOTOS, keep.on, keep::set),
        VisorToggle("confirm_on_display", R.string.confirm_on_display, R.string.confirm_on_display_sub, Topic.META_AI, confirm.on, confirm::set),
        VisorToggle("cards_on_display", R.string.cards_on_display, R.string.cards_on_display_sub, Topic.META_AI, cards.on, cards::set),
        VisorToggle("wifi_aware", R.string.wifi_aware, R.string.wifi_aware_sub, Topic.LIVE, aware.on, aware::set),
    )

    override val unoffered: StateFlow<Set<String>> = assistant.config.map(::unofferedOf).stateIn(scope, SharingStarted.Eagerly, unofferedOf(assistant.config.value))

    private fun unofferedOf(c: AssistantConfig): Set<String> = buildSet {
        if (c.provider.search == null) add("web")
        if (!c.provider.audio) add("audio_input")
        if (!c.vision) add("always_photo")
    }

    override fun byId(id: String): VisorToggle? = all.firstOrNull { it.id == id }
}
