package com.macedonga.visor.presentation.navigation

import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.domain.model.settings.Topic
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A screen that shows the pair on the one stage under all screens. */
sealed interface PairKey : NavKey

@Serializable
data object HomeKey : PairKey

@Serializable
data object DeviceKey : NavKey

/** The setup: from the welcome on the first run, otherwise straight to what is left to do. */
@Serializable
data class OnboardingKey(val welcome: Boolean = false, val login: Boolean = false, val address: String? = null) : PairKey

@Serializable
data object LoginKey : NavKey

@Serializable
data object EventLogKey : NavKey

@Serializable
data object MediaKey : NavKey

@Serializable
data object SettingsKey : PairKey

@Serializable
data class SettingsGroupKey(val group: String) : NavKey

@Serializable
data object MetaAiKey : NavKey

@Serializable
data object LiveKey : PairKey

@Serializable
data object MirrorKey : NavKey

@Serializable
data object FlagsKey : NavKey

@Serializable
data object BatteryKey : NavKey

@Serializable
data object FindMyKey : NavKey

@Serializable
data object RemindersKey : NavKey

@Serializable
data object VoiceNotesKey : NavKey

@Serializable
data object AutoCaptureKey : NavKey

@Serializable
data object ConversationFocusKey : NavKey

@Serializable
data object HearingCorrectionKey : NavKey

@Serializable
data object HearingTestKey : PairKey

@Serializable
data object WakeWordKey : PairKey

@Serializable
data object LiveSettingsKey : NavKey

@Serializable
data object LanguageKey : NavKey

@Serializable
data object AssistantSettingsKey : NavKey

@Serializable
data object MemoriesKey : NavKey

@Serializable
data object IntegrationsKey : NavKey

@Serializable
data class IntegrationKey(val id: String) : NavKey

@Serializable
data class LiveSessionKey(val conversation: String) : NavKey

/** Saved in the back stack as the topic's name, under the name it always had. */
@Serializable
data class TopicKey(@SerialName("name") val topic: Topic) : NavKey

@Serializable
data object GlassesKey : NavKey

@Serializable
data object AdvancedKey : NavKey

@Serializable
data object AppsKey : NavKey

@Serializable
data class BackupKey(val onboarding: Boolean = false) : NavKey

@Serializable
data object AboutKey : NavKey

@Serializable
data object PhoneAccessKey : NavKey

@Serializable
data object NotifyAppsKey : NavKey

@Serializable
data object PrompterKey : NavKey

@Serializable
data object GesturesKey : NavKey

@Serializable
data object CaptionsKey : NavKey

@Serializable
data object RequestLogKey : NavKey

@Serializable
data object WifiNetworksKey : NavKey

@Serializable
data object AccountsKey : NavKey
