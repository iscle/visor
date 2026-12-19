package com.macedonga.visor.outside

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.data.developer.DeveloperMode
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.domain.model.glasses.LinkState
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

@AndroidEntryPoint
class DeveloperReceiver : BroadcastReceiver() {
    @Inject lateinit var developer: DeveloperMode

    override fun onReceive(context: Context, intent: Intent) {
        developer.scope.launch { developer.handle(intent) }
    }
}

/** The same, for whatever starts activities: launcher shortcuts and automation apps. It shows nothing. */
@AndroidEntryPoint
class DeveloperActivity : ComponentActivity() {
    @Inject lateinit var connection: GlassesConnection
    @Inject lateinit var developer: DeveloperMode

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val asked = intent
        // Woken from here, while the activity is in front, the connection may start from the background.
        if (connection.state.value.link != LinkState.READY) runCatching { GlassesService.reconnect(this) }
        developer.scope.launch { developer.handle(asked) }
        finish()
    }
}
