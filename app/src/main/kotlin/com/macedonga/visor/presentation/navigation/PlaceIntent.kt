package com.macedonga.visor.presentation.navigation

import android.content.Intent
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.domain.model.setup.Destination

/** The extra a notification, the widget, the tile or a launcher shortcut (res/xml/shortcuts.xml) names its [Destination] in. */
const val EXTRA_OPEN = "open"

/** The place this intent opens. */
fun Intent?.place(): Destination? =
    // From the recent apps, an intent is the one the task began with: its place was opened long ago.
    if (this == null || flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) null
    else Destination.of(getStringExtra(EXTRA_OPEN))

/** The back stack the app opens with at this place: the home, the setup the first time, and this place's screen. */
fun Destination?.startKeys(firstRun: Boolean): List<NavKey> =
    listOfNotNull(HomeKey, OnboardingKey(welcome = true).takeIf { firstRun }, this?.navKey())

/** The screen this place opens; null for the one that is not a screen. */
fun Destination.navKey(): NavKey? = when (this) {
    Destination.GALLERY -> MediaKey
    Destination.META_AI -> MetaAiKey
    Destination.ACCOUNTS -> AccountsKey
    Destination.REMINDERS -> RemindersKey
    Destination.LIVE -> LiveKey
    Destination.UPDATE -> null
}
