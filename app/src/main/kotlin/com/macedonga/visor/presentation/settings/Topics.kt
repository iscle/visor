package com.macedonga.visor.presentation.settings

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.settings.Feature
import com.macedonga.visor.domain.model.settings.FeaturePin
import com.macedonga.visor.domain.model.settings.GlassesPin
import com.macedonga.visor.domain.model.settings.Topic
import com.macedonga.visor.domain.model.settings.toPin
import com.macedonga.visor.domain.repository.glasses.LastSeenRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.util.uiState
import kotlinx.coroutines.flow.StateFlow

val Topic.icon: ImageVector
    get() = when (this) {
        Topic.META_AI -> VisorIcons.Voice
        Topic.LANGUAGE -> VisorIcons.Globe
        Topic.NOTIFICATIONS -> VisorIcons.Bell
        Topic.CONTROLS -> VisorIcons.Touch
        Topic.BAND -> VisorIcons.Pulse
        Topic.SOUND -> VisorIcons.Speaker
        Topic.HEARING -> VisorIcons.Ear
        Topic.WEAR -> VisorIcons.Battery
        Topic.CAMERA -> VisorIcons.Camera
        Topic.PHOTOS -> VisorIcons.Gallery
        Topic.LIVE -> VisorIcons.Live
        Topic.PRIVACY -> VisorIcons.Shield
        Topic.PHONE -> VisorIcons.Phone
    }

val Feature.icon: ImageVector
    get() = when (this) {
        Feature.CONVERSATION_FOCUS -> VisorIcons.Ear
        Feature.HEARING_CORRECTION -> VisorIcons.HearingAid
        Feature.GROUP_CONVERSATIONS -> VisorIcons.People
        Feature.ALARMS -> VisorIcons.Timer
        Feature.SPATIAL_AUDIO -> VisorIcons.Speaker
        Feature.FOLLOW_UPS -> VisorIcons.Chat
        Feature.BATTERY_HISTORY -> VisorIcons.Battery
        Feature.ADAPTIVE_CHARGING -> VisorIcons.Bolt
    }

/** A tile's icon: the setting's own where it has one, else its topic's. */
fun String.tileIcon(): ImageVector = when (this) {
    "g:sg_do_not_disturb" -> VisorIcons.Moon
    "g:wakeword_enabled", "v:audio_input" -> VisorIcons.Voice
    "v:notifications" -> VisorIcons.Bell
    "g:battery_saver_mode_enabled" -> VisorIcons.Battery
    "g:wear_detection_enabled" -> VisorIcons.Glasses
    "g:camera_use_enabled", "v:always_photo" -> VisorIcons.Camera
    "g:sg_headphone_mode_enabled", "g:spatial_media_enabled" -> VisorIcons.Speaker
    else -> when (val p = this.toPin()) {
        is GlassesPin -> Topic.of(p.key)?.icon
        is FeaturePin -> Feature.byId(p.id)?.icon
        else -> null
    } ?: VisorIcons.Settings
}

/** The selected pair's model: as read now, else as it last said. */
internal fun ViewModel.selectedProduct(settings: GlassesSettingsRepository, lastSeen: LastSeenRepository): StateFlow<Int?> =
    uiState(settings.state, lastSeen.product) { settings.state.value.product ?: lastSeen.product.value }
