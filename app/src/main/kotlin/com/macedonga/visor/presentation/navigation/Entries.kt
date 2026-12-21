package com.macedonga.visor.presentation.navigation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.presentation.assistant.LiveSessionScreen
import com.macedonga.visor.presentation.assistant.MemoriesScreen
import com.macedonga.visor.presentation.assistant.MetaAiScreen
import com.macedonga.visor.presentation.autocapture.AutoCaptureScreen
import com.macedonga.visor.presentation.battery.BatteryScreen
import com.macedonga.visor.presentation.device.DeviceScreen
import com.macedonga.visor.presentation.display.CaptionsScreen
import com.macedonga.visor.presentation.display.DisplayTool
import com.macedonga.visor.presentation.display.GesturesScreen
import com.macedonga.visor.presentation.display.PrompterScreen
import com.macedonga.visor.presentation.features.ConversationFocusScreen
import com.macedonga.visor.presentation.features.HearingCorrectionScreen
import com.macedonga.visor.presentation.features.HearingTestScreen
import com.macedonga.visor.presentation.findmy.FindMyScreen
import com.macedonga.visor.presentation.gallery.GalleryScreen
import com.macedonga.visor.presentation.home.HomeScreen
import com.macedonga.visor.presentation.language.LanguageScreen
import com.macedonga.visor.presentation.live.LiveScreen
import com.macedonga.visor.presentation.live.LiveSettingsScreen
import com.macedonga.visor.presentation.live.MirrorScreen
import com.macedonga.visor.presentation.log.EventLogScreen
import com.macedonga.visor.presentation.log.RequestLogScreen
import com.macedonga.visor.presentation.login.NativeLoginPage
import com.macedonga.visor.presentation.notes.VoiceNotesScreen
import com.macedonga.visor.presentation.onboarding.OnboardingScreen
import com.macedonga.visor.presentation.reminders.RemindersScreen
import com.macedonga.visor.presentation.settings.AboutScreen
import com.macedonga.visor.presentation.settings.AccountsScreen
import com.macedonga.visor.presentation.settings.AdvancedScreen
import com.macedonga.visor.presentation.settings.AppsScreen
import com.macedonga.visor.presentation.settings.AssistantSettingsScreen
import com.macedonga.visor.presentation.settings.BackupScreen
import com.macedonga.visor.presentation.settings.FlagsScreen
import com.macedonga.visor.presentation.settings.GlassesPage
import com.macedonga.visor.presentation.settings.IntegrationScreen
import com.macedonga.visor.presentation.settings.IntegrationsScreen
import com.macedonga.visor.presentation.settings.NotifyAppsScreen
import com.macedonga.visor.presentation.settings.PhoneAccessScreen
import com.macedonga.visor.presentation.settings.SettingsGroupScreen
import com.macedonga.visor.presentation.settings.SettingsScreen
import com.macedonga.visor.presentation.settings.TopicScreen
import com.macedonga.visor.presentation.settings.WakeWordScreen
import com.macedonga.visor.presentation.settings.WifiNetworksScreen

/** The home, the setup and what they open. */
internal fun EntryProviderScope<NavKey>.homeEntries(nav: Navigator, onboarded: () -> Unit, connect: (GlassesTarget) -> Unit) {
    entry<HomeKey> {
        HomeScreen(
            returning = nav.homeReturn,
            onSetUp = { nav.open(OnboardingKey()) },
            onChangeOwner = { nav.open(OnboardingKey(login = true, address = it)) },
            onMedia = { nav.open(MediaKey) },
            onLive = { nav.open(LiveKey) },
            onMetaAi = { nav.open(MetaAiKey) },
            onSettings = { nav.open(SettingsKey) },
            onDisplayTool = { tool ->
                when (tool) {
                    DisplayTool.TELEPROMPTER -> nav.open(PrompterKey)
                    DisplayTool.CAPTIONS -> nav.open(CaptionsKey)
                    DisplayTool.GESTURES -> nav.open(GesturesKey)
                    DisplayTool.MIRROR -> nav.open(MirrorKey)
                }
            },
        )
    }
    entry<DeviceKey> { DeviceScreen() }
    entry<OnboardingKey> { key ->
        OnboardingScreen(
            welcome = key.welcome,
            login = key.login,
            address = key.address,
            onLogin = { nav.open(LoginKey) },
            onRestore = { nav.open(BackupKey(onboarding = true)) },
            onEventLog = { nav.open(EventLogKey) },
            onDone = { target ->
                onboarded()
                nav.home()
                connect(target)
            },
            onLeave = {
                onboarded()
                nav.leave(key)
            },
        )
    }
    entry<LoginKey> { NativeLoginPage(onDone = nav::back) }
    entry<BackupKey> { key ->
        BackupScreen(
            onboarding = key.onboarding,
            onContinue = {
                onboarded()
                nav.home()
            },
        )
    }
}

/** Meta AI and its settings. */
internal fun EntryProviderScope<NavKey>.assistantEntries(nav: Navigator) {
    entry<MetaAiKey> {
        MetaAiScreen(
            onSettings = { nav.open(AssistantSettingsKey) },
            onMemories = { nav.open(MemoriesKey) },
            onSession = { nav.open(LiveSessionKey(it)) },
        )
    }
    entry<MemoriesKey> { MemoriesScreen() }
    entry<LiveSessionKey> { key -> LiveSessionScreen(key.conversation, onMemories = { nav.open(MemoriesKey) }) }
    entry<AssistantSettingsKey> { AssistantSettingsScreen(nav::open) }
    entry<IntegrationsKey> { IntegrationsScreen(nav::open) }
    entry<IntegrationKey> { key ->
        IntegrationScreen(key.id, onGone = { nav.leave(key) })
    }
    entry<WakeWordKey> { WakeWordScreen() }
}

/** The gallery, the Live view and the mirror. */
internal fun EntryProviderScope<NavKey>.captureEntries(nav: Navigator) {
    entry<MediaKey> { GalleryScreen() }
    entry<LiveKey>(metadata = crossFade(LIVE_FADE_MS)) {
        LiveScreen(
            onClose = { streamed ->
                if (streamed) nav.homeReturn.fromLive = true
                nav.back()
            },
            onSettings = { nav.open(LiveSettingsKey) },
            onOpen = { nav.open(MediaKey) },
        )
    }
    entry<LiveSettingsKey> { LiveSettingsScreen() }
    entry<MirrorKey> { MirrorScreen() }
}

/** The glasses' own features and the Display's tools. */
internal fun EntryProviderScope<NavKey>.featureEntries(nav: Navigator) {
    entry<ConversationFocusKey> { ConversationFocusScreen() }
    entry<HearingCorrectionKey> { HearingCorrectionScreen(nav::open) }
    entry<HearingTestKey> { HearingTestScreen() }
    entry<LanguageKey> { LanguageScreen() }
    entry<PrompterKey> { PrompterScreen() }
    entry<GesturesKey> { GesturesScreen(nav::open) }
    entry<CaptionsKey> { CaptionsScreen() }
}

/** The settings and their pages. */
internal fun EntryProviderScope<NavKey>.settingsEntries(nav: Navigator) {
    entry<SettingsKey>(metadata = crossFade(SETTINGS_FADE_MS)) { SettingsScreen(nav::open) }
    entry<TopicKey> { TopicScreen(it.topic, nav::open) }
    entry<SettingsGroupKey> { SettingsGroupScreen(it.group) }
    entry<GlassesKey> { GlassesPage(nav::open) }
    entry<BatteryKey> { BatteryScreen(nav::open) }
    entry<FindMyKey> { FindMyScreen() }
    entry<RemindersKey> { RemindersScreen() }
    entry<VoiceNotesKey> { VoiceNotesScreen() }
    entry<AutoCaptureKey> { AutoCaptureScreen() }
    entry<AdvancedKey> { AdvancedScreen(nav::open) }
    entry<AppsKey> { AppsScreen() }
    entry<FlagsKey> { FlagsScreen() }
    entry<PhoneAccessKey> { PhoneAccessScreen() }
    entry<NotifyAppsKey> { NotifyAppsScreen() }
    entry<WifiNetworksKey> { WifiNetworksScreen() }
    entry<AccountsKey> { AccountsScreen() }
    entry<EventLogKey> { EventLogScreen() }
    entry<RequestLogKey> { RequestLogScreen() }
    entry<AboutKey> { AboutScreen() }
}
