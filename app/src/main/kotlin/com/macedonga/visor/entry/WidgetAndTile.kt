package com.macedonga.visor.entry

import android.content.Context
import com.macedonga.visor.data.outside.HomeSurfaces
import com.macedonga.visor.data.outside.WidgetSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Pushes each change to the widget and the Quick Settings tile. */
class WidgetAndTile @Inject constructor(@ApplicationContext private val context: Context) : HomeSurfaces {
    override suspend fun show(glimpse: WidgetSnapshot) {
        context.showWidgets(glimpse)
        GlassesTile.ask(context)
    }
}
