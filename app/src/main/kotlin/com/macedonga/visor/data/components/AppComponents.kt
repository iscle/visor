package com.macedonga.visor.data.components

import android.content.ComponentName
import android.content.Intent
import com.macedonga.visor.domain.model.setup.Destination

/** Visor's own Android components, which the entry layer declares: data names them through this, never by class. */
interface AppComponents {
    /** The notification listener: the phone's media sessions and notifications reach Visor through it. */
    val mirrorListener: ComponentName

    /** What only developer mode turns on: the intents' activity and receiver, and the frame service. */
    val developerOnly: List<ComponentName>

    /** The activity that carries out the developer intent [action]. */
    fun developerIntent(action: String): Intent

    /** Visor's main screen, opened at [place]. */
    fun screen(place: Destination): Intent

    /** The screen that asks the wearer about installing the toolkit, from the background. */
    fun toolkitScreen(): Intent
}
