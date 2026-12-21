package com.macedonga.visor.data.phone

import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.repository.setup.CompanionRepository
import com.macedonga.visor.util.companionAssociated
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable

@Singleton
class DefaultCompanionRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    stores: Stores,
    private val log: DefaultEventLogRepository,
) : CompanionRepository {
    private val saved = stores.part(Shelf.SETTINGS, "companion", Known())

    /** Phone access asks again at any time. */
    override fun firstAsk(address: String): Boolean {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP) || context.companionAssociated()) return false
        if (address.uppercase() in saved.value.asked) return false
        saved.update { it.copy(asked = it.asked + address.uppercase()) }
        return true
    }

    /**
     * Has Android tell [com.macedonga.visor.entry.GlassesPresence] when each association's glasses appear, once per
     * association. Android keeps observing across restarts, and on some phones each repeat leaves one more Bluetooth
     * scanner running, until no app on the phone can scan at all.
     */
    override fun observe() {
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return
        val before = saved.value.observed
        val observed = mutableSetOf<String>()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                for (association in cdm.myAssociations) {
                    val key = "id:${association.id}"
                    if (key !in before) cdm.startObservingDevicePresence(ObservingDevicePresenceRequest.Builder().setAssociationId(association.id).build())
                    observed += key
                }
            } else {
                @Suppress("DEPRECATION")
                for (address in cdm.associations) {
                    val key = "mac:${address.uppercase()}"
                    if (key !in before) cdm.startObservingDevicePresence(address)
                    observed += key
                }
            }
        }.onFailure { log.add("Companion presence not observed: ${it.message}") }
        // Associations that are gone drop out, so one made again is observed again.
        saved.update { it.copy(observed = observed) }
    }

    /** The glasses [asked] about, by address, and the associations [observed]. */
    @Serializable
    private data class Known(val asked: Set<String> = emptySet(), val observed: Set<String> = emptySet())
}
