package com.macedonga.visor.entry

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.macedonga.visor.data.developer.DefaultDeveloperRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.domain.model.glasses.LinkState
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

@AndroidEntryPoint
class DeveloperReceiver : BroadcastReceiver() {
    @Inject lateinit var developer: DefaultDeveloperRepository

    override fun onReceive(context: Context, intent: Intent) {
        developer.scope.launch { developer.handle(intent) }
    }
}

/** The same, for whatever starts activities: launcher shortcuts and automation apps. It shows nothing. */
@AndroidEntryPoint
class DeveloperActivity : ComponentActivity() {
    @Inject lateinit var connection: DefaultGlassesRepository
    @Inject lateinit var developer: DefaultDeveloperRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val asked = intent
        // Woken from here, while the activity is in front, the connection may start from the background.
        if (connection.state.value.link != LinkState.READY) runCatching { GlassesService.reconnect(this) }
        developer.scope.launch { developer.handle(asked) }
        finish()
    }
}
