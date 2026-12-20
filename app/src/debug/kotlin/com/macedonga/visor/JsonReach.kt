package com.macedonga.visor

import com.macedonga.visor.data.account.MetaLogin
import com.macedonga.visor.data.assistant.Assistant
import com.macedonga.visor.data.assistant.AssistantConfigStore
import com.macedonga.visor.data.assistant.ChatGptPlan
import com.macedonga.visor.data.assistant.Diary
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.assistant.mcp.McpHub
import com.macedonga.visor.data.assistant.mcp.McpStore
import com.macedonga.visor.data.backup.Backups
import com.macedonga.visor.data.band.BandLink
import com.macedonga.visor.data.band.Bands
import com.macedonga.visor.data.developer.DeveloperMode
import com.macedonga.visor.data.display.CaptionTranscripts
import com.macedonga.visor.data.display.Captions
import com.macedonga.visor.data.features.Features
import com.macedonga.visor.data.gallery.ImportChoice
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.settings.GlassesSettings
import com.macedonga.visor.data.identity.IdentityStore
import com.macedonga.visor.data.internet.BloksRelay
import com.macedonga.visor.data.internet.DataFetcher
import com.macedonga.visor.data.kit.KitGrants
import com.macedonga.visor.data.kit.KitNetwork
import com.macedonga.visor.data.kit.KitRoutes
import com.macedonga.visor.data.kit.KitTools
import com.macedonga.visor.data.kit.KitWebApps
import com.macedonga.visor.data.kit.KitWebhooks
import com.macedonga.visor.data.kit.NetworkClients
import com.macedonga.visor.data.live.LiveSettingsStore
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.data.maps.MapsConstellation
import com.macedonga.visor.data.maps.PlaceSearch
import com.macedonga.visor.data.media.Albums
import com.macedonga.visor.data.media.GlassesConfig
import com.macedonga.visor.data.media.MediaImport
import com.macedonga.visor.data.notifications.NotifyApps
import com.macedonga.visor.data.notifications.NotifyChoice
import com.macedonga.visor.data.pairs.LastSeen
import com.macedonga.visor.data.pairs.Looks
import com.macedonga.visor.data.pairs.Pairs
import com.macedonga.visor.data.phone.PhoneCalls
import com.macedonga.visor.data.phone.SpotifySearch
import com.macedonga.visor.data.preferences.Pins
import com.macedonga.visor.data.toolkit.BriefingCards
import com.macedonga.visor.data.toolkit.ToolkitStore
import com.macedonga.visor.data.update.Updates
import com.macedonga.visor.data.webapps.Panels
import com.macedonga.visor.data.webapps.WebAppBluetooth
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** What the JSON tests take from the graph; never built into a release. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface JsonReach {
    fun backups(): Backups
    fun assistantConfigStore(): AssistantConfigStore
    fun identityStore(): IdentityStore
    fun diary(): Diary
    fun mcpHub(): McpHub
    fun mcpStore(): McpStore
    fun chatGptPlan(): ChatGptPlan
    fun timers(): Timers
    fun glassesConnection(): GlassesConnection
    fun glassesConfig(): GlassesConfig
    fun glassesSettings(): GlassesSettings
    fun mediaImport(): MediaImport
    fun bands(): Bands
    fun toolkitStore(): ToolkitStore
    fun networkClients(): NetworkClients
    fun kitNetwork(): KitNetwork
    fun kitRoutes(): KitRoutes
    fun bandLink(): BandLink
    fun kitGrants(): KitGrants
    fun kitWebApps(): KitWebApps
    fun kitTools(): KitTools
    fun kitWebhooks(): KitWebhooks
    fun looks(): Looks
    fun lastSeen(): LastSeen
    fun captionTranscripts(): CaptionTranscripts
    fun captions(): Captions
    fun metaLogin(): MetaLogin
    fun spotifySearch(): SpotifySearch
    fun panels(): Panels
    fun bloksRelay(): BloksRelay
    fun dataFetcher(): DataFetcher
    fun phoneCalls(): PhoneCalls
    fun placeSearch(): PlaceSearch
    fun mapsConstellation(): MapsConstellation
    fun webAppBluetooth(): WebAppBluetooth
    fun updates(): Updates
    fun briefingCards(): BriefingCards
    fun developerMode(): DeveloperMode
    fun pins(): Pins
    fun notifyApps(): NotifyApps
    fun notifyChoice(): NotifyChoice
    fun albums(): Albums
    fun features(): Features
    fun liveSettingsStore(): LiveSettingsStore
    fun importChoice(): ImportChoice
    fun eventLog(): EventLog
    fun pairs(): Pairs
    fun metaAssistant(): Assistant
}
