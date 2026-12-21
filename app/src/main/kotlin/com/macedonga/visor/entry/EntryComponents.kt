package com.macedonga.visor.entry

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.macedonga.visor.MainActivity
import com.macedonga.visor.data.components.AppComponents
import com.macedonga.visor.domain.model.setup.Destination
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** The components this layer declares, for data. */
class EntryComponents @Inject constructor(@ApplicationContext private val context: Context) : AppComponents {
    override val mirrorListener = ComponentName(context, MirrorListener::class.java)

    override val developerOnly = listOf(DeveloperActivity::class.java, DeveloperReceiver::class.java, FrameService::class.java)
        .map { ComponentName(context, it) }

    override fun developerIntent(action: String): Intent = Intent(action).setClass(context, DeveloperActivity::class.java)

    override fun screen(place: Destination): Intent = MainActivity.intent(context, place)

    override fun toolkitScreen(): Intent = Intent(context, ToolkitActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
