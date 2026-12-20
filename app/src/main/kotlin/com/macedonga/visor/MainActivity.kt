package com.macedonga.visor

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.macedonga.visor.domain.model.setup.Place
import com.macedonga.visor.presentation.navigation.VisorNav
import com.macedonga.visor.presentation.theme.VisorTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

/** Hosts every screen; notifications, shortcuts, the widget and the tile open their [Place] here. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    // Each is taken once, and waits here until the screens are up.
    private val places = Channel<Place>(Channel.CONFLATED)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val launched = savedInstanceState == null
        if (launched) take(intent)
        // The mark opens the app where the system splash leaves it, unless the launch goes straight somewhere else.
        val mark = launched && intent?.hasExtra(EXTRA_OPEN) != true
        setContent {
            VisorTheme { VisorNav(places.receiveAsFlow(), mark) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent?) {
        Place.of(intent?.getStringExtra(EXTRA_OPEN))?.let(places::trySend)
    }

    companion object {
        private const val EXTRA_OPEN = "open"

        /** Opens the app, at [place] if given. */
        fun intent(context: Context, place: Place? = null): Intent =
            Intent(context, MainActivity::class.java).apply { if (place != null) putExtra(EXTRA_OPEN, place.extra) }
    }
}
