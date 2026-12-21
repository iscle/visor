package com.macedonga.visor

import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.backup.DefaultBackupRepository
import com.macedonga.visor.data.band.DefaultBandRecordRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.notifications.DefaultNotifyChoiceRepository
import com.macedonga.visor.data.pairs.DefaultLastSeenRepository
import com.macedonga.visor.data.phone.DefaultSpotifyRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** What the tests take from the graph; never built into a release. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface Reach {
    fun backups(): DefaultBackupRepository
    fun assistant(): DefaultAssistantConfigRepository
    fun identities(): DefaultOwnedPairsRepository
    fun bands(): DefaultBandRecordRepository
    fun spotify(): DefaultSpotifyRepository
    fun notifyChoice(): DefaultNotifyChoiceRepository
    fun connection(): DefaultGlassesRepository
    fun glassesSettings(): DefaultGlassesSettingsRepository
    fun lastSeen(): DefaultLastSeenRepository
}
