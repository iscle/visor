package com.macedonga.visor.data.phone

import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.domain.repository.setup.CompanionRepository
import com.macedonga.visor.util.companionAssociated
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Companions @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: EventLog,
) : CompanionRepository {
    private val prefs = context.getSharedPreferences("companion", Context.MODE_PRIVATE)

    /** Phone access asks again at any time. */
    override fun firstAsk(address: String): Boolean {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP) || companionAssociated(context)) return false
        val asked = prefs.getStringSet(ASKED, emptySet()).orEmpty()
        if (address.uppercase() in asked) return false
        prefs.edit().putStringSet(ASKED, asked + address.uppercase()).apply()
        return true
    }

    /**
     * Has Android tell [com.macedonga.visor.entry.GlassesPresence] when each association's glasses appear, once per
     * association. Android keeps observing across restarts, and on some phones each repeat leaves one more Bluetooth
     * scanner running, until no app on the phone can scan at all.
     */
    override fun observe() {
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return
        val before = prefs.getStringSet(OBSERVED, emptySet()).orEmpty()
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
        prefs.edit().putStringSet(OBSERVED, observed).apply()
    }

    private companion object {
        const val ASKED = "asked"
        const val OBSERVED = "observed"
    }
}
