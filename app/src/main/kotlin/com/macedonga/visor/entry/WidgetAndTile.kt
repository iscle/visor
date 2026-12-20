package com.macedonga.visor.entry

import android.content.Context
import com.macedonga.visor.data.outside.Glimpse
import com.macedonga.visor.data.outside.OutsideSurfaces
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Pushes each change to the widget and the Quick Settings tile. */
class WidgetAndTile @Inject constructor(@ApplicationContext private val context: Context) : OutsideSurfaces {
    override suspend fun show(glimpse: Glimpse) {
        showWidgets(context, glimpse)
        GlassesTile.ask(context)
    }
}
