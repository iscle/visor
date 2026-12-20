package com.macedonga.visor

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.macedonga.visor.domain.model.setup.Place
import com.macedonga.visor.presentation.navigation.EXTRA_OPEN
import com.macedonga.visor.presentation.navigation.VisorNav
import com.macedonga.visor.presentation.navigation.placeOf
import com.macedonga.visor.presentation.theme.VisorTheme
import dagger.hilt.android.AndroidEntryPoint

/** Hosts every screen; notifications, shortcuts, the widget and the tile open their [Place] here, which VisorNav reads. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The mark opens the app where the system splash leaves it, unless the launch goes straight somewhere else.
        val mark = savedInstanceState == null && placeOf(intent) == null
        setContent {
            VisorTheme { VisorNav(mark) }
        }
    }

    companion object {
        /** Opens the app, at [place] if given. */
        fun intent(context: Context, place: Place? = null): Intent =
            Intent(context, MainActivity::class.java).apply { if (place != null) putExtra(EXTRA_OPEN, place.extra) }
    }
}
