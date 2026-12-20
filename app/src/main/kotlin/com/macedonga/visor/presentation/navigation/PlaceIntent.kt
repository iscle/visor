package com.macedonga.visor.presentation.navigation

import android.content.Intent
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.domain.model.setup.Place

/** The extra a notification, the widget, the tile or a launcher shortcut (res/xml/shortcuts.xml) names its [Place] in. */
const val EXTRA_OPEN = "open"

fun placeOf(intent: Intent?): Place? =
    // From the recent apps, an intent is the one the task began with: its place was opened long ago.
    if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) null
    else Place.of(intent.getStringExtra(EXTRA_OPEN))

/** The back stack the app opens with: the home, the setup the first time, and the screen of [launch]. */
fun startOf(firstRun: Boolean, launch: Place?): List<NavKey> =
    listOfNotNull(HomeKey, OnboardingKey(welcome = true).takeIf { firstRun }, launch?.let(::keyOf))

/** The screen [place] opens; null for the one that is not a screen. */
fun keyOf(place: Place): NavKey? = when (place) {
    Place.GALLERY -> MediaKey
    Place.META_AI -> MetaAiKey
    Place.ACCOUNTS -> AccountsKey
    Place.REMINDERS -> RemindersKey
    Place.LIVE -> LiveKey
    Place.UPDATE -> null
}
