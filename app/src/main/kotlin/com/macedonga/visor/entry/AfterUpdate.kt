package com.macedonga.visor.entry

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.phone.DefaultCompanionRepository
import com.macedonga.visor.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MY_PACKAGE_REPLACED: an update kills the service, and the glasses already in reach raise no presence event for it.
 * Starts the connection again, as [GlassesPresence] does, and asks Android for the presence once more.
 */
@AndroidEntryPoint
class AfterUpdate : BroadcastReceiver() {

    @Inject lateinit var store: DefaultOwnedPairsRepository

    @Inject lateinit var companions: DefaultCompanionRepository

    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        companions.observe()
        // Read off the main thread; the broadcast is held open until it is done.
        val pending = goAsync()
        scope.launch {
            try {
                if (withContext(Dispatchers.IO) { store.all().isNotEmpty() }) GlassesService.reconnect(context)
            } finally {
                pending.finish()
            }
        }
    }
}
