package com.macedonga.visor.presentation.navigation

import android.content.Intent
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.domain.model.setup.Place

/** The extra a notification, the widget, the tile or a launcher shortcut (res/xml/shortcuts.xml) names its [Place] in. */
const val EXTRA_OPEN = "open"

fun placeOf(intent: Intent?): Place? = Place.of(intent?.getStringExtra(EXTRA_OPEN))

/** The screen [place] opens; null for the one that is not a screen. */
fun keyOf(place: Place): NavKey? = when (place) {
    Place.GALLERY -> MediaKey
    Place.META_AI -> MetaAiKey
    Place.ACCOUNTS -> AccountsKey
    Place.REMINDERS -> RemindersKey
    Place.LIVE -> LiveKey
    Place.UPDATE -> null
}
