package com.macedonga.visor

import com.macedonga.visor.data.assistant.AssistantConfigStore
import com.macedonga.visor.data.backup.Backups
import com.macedonga.visor.data.band.Bands
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.settings.GlassesSettings
import com.macedonga.visor.data.identity.IdentityStore
import com.macedonga.visor.data.notifications.NotifyChoice
import com.macedonga.visor.data.pairs.LastSeen
import com.macedonga.visor.data.phone.SpotifySearch
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** What the tests take from the graph; never built into a release. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface Reach {
    fun backups(): Backups
    fun assistant(): AssistantConfigStore
    fun identities(): IdentityStore
    fun bands(): Bands
    fun spotify(): SpotifySearch
    fun notifyChoice(): NotifyChoice
    fun connection(): GlassesConnection
    fun glassesSettings(): GlassesSettings
    fun lastSeen(): LastSeen
}
