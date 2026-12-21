package com.macedonga.visor

import com.macedonga.visor.data.account.MetaLogin
import com.macedonga.visor.data.assistant.Assistant
import com.macedonga.visor.data.assistant.AssistantConfigStore
import com.macedonga.visor.data.assistant.ChatGptPlan
import com.macedonga.visor.data.assistant.WakePhrases
import com.macedonga.visor.data.assistant.mcp.McpStore
import com.macedonga.visor.data.backup.Backups
import com.macedonga.visor.data.band.BandLink
import com.macedonga.visor.data.developer.DeveloperMode
import com.macedonga.visor.data.display.CaptionPacks
import com.macedonga.visor.data.display.CaptionsChoices
import com.macedonga.visor.data.display.PrompterScript
import com.macedonga.visor.data.features.Features
import com.macedonga.visor.data.gallery.ImportChoice
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.settings.GlassesSettings
import com.macedonga.visor.data.identity.IdentityStore
import com.macedonga.visor.data.identity.MetaGraph
import com.macedonga.visor.data.kit.KitGrants
import com.macedonga.visor.data.kit.KitWebApps
import com.macedonga.visor.data.kit.NetworkClients
import com.macedonga.visor.data.language.LanguageInstaller
import com.macedonga.visor.data.link.ClassicBond
import com.macedonga.visor.data.live.LiveSettingsStore
import com.macedonga.visor.data.live.LiveStream
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.data.maps.MapsStore
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.Albums
import com.macedonga.visor.data.media.GlassesConfig
import com.macedonga.visor.data.media.MediaImport
import com.macedonga.visor.data.notifications.NotifyApps
import com.macedonga.visor.data.notifications.NotifyChoice
import com.macedonga.visor.data.pairs.LastSeen
import com.macedonga.visor.data.pairs.Looks
import com.macedonga.visor.data.phone.Companions
import com.macedonga.visor.data.phone.PhoneActions
import com.macedonga.visor.data.phone.SpotifySearch
import com.macedonga.visor.data.preferences.CardsOnDisplay
import com.macedonga.visor.data.preferences.ConfirmOnDisplay
import com.macedonga.visor.data.preferences.KeepOnGlasses
import com.macedonga.visor.data.preferences.PhoneSteady
import com.macedonga.visor.data.preferences.Pins
import com.macedonga.visor.data.setup.FirstRun
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.data.update.StarAsk
import com.macedonga.visor.data.update.Updates
import com.macedonga.visor.data.webapps.WebAppBluetooth
import com.macedonga.visor.di.Staying
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import okhttp3.OkHttpClient

/** Every class that keeps a setting, and what the tests need to work them; never built into a release. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface StoreReach {
    fun stores(): Stores
    fun httpClient(): OkHttpClient
    fun ktorClient(): HttpClient
    @Staying
    fun stayingKtorClient(): HttpClient
    fun metaGraph(): MetaGraph
    fun assistantRepository(): AssistantRepository
    fun airship(): AirshipReceiver
    fun albums(): Albums
    fun answering(): Assistant
    fun assistantConfig(): AssistantConfigStore
    fun backups(): Backups
    fun band(): BandLink
    fun captionPacks(): CaptionPacks
    fun captionsChoices(): CaptionsChoices
    fun companions(): Companions
    fun cards(): CardsOnDisplay
    fun chatGpt(): ChatGptPlan
    fun classicBond(): ClassicBond
    fun config(): GlassesConfig
    fun confirm(): ConfirmOnDisplay
    fun connection(): GlassesConnection
    fun developer(): DeveloperMode
    fun features(): Features
    fun firstRun(): FirstRun
    fun identities(): IdentityStore
    fun importChoice(): ImportChoice
    fun keep(): KeepOnGlasses
    fun kitClients(): NetworkClients
    fun kitGrants(): KitGrants
    fun kitWebApps(): KitWebApps
    fun languages(): LanguageInstaller
    fun lastSeen(): LastSeen
    fun live(): LiveStream
    fun liveSettings(): LiveSettingsStore
    fun log(): EventLog
    fun looks(): Looks
    fun maps(): MapsStore
    fun mcp(): McpStore
    fun media(): MediaImport
    fun metaLogin(): MetaLogin
    fun notifyApps(): NotifyApps
    fun notifyChoice(): NotifyChoice
    fun phone(): PhoneActions
    fun pins(): Pins
    fun prompter(): PrompterScript
    fun settings(): GlassesSettings
    fun spotify(): SpotifySearch
    fun star(): StarAsk
    fun steady(): PhoneSteady
    fun updates(): Updates
    fun wakePhrases(): WakePhrases
    fun webApps(): WebAppBluetooth
}
