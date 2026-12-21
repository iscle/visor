package com.macedonga.visor.entry

import android.content.Context
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** [ConnectionControl] as intents to [GlassesService]. */
class GlassesServiceControl @Inject constructor(@ApplicationContext private val context: Context) : ConnectionControl {
    override val stoppedByUser: StateFlow<Boolean> = GlassesService.stoppedByUser
    override fun start(target: GlassesTarget?) = GlassesService.start(context, target)
    override fun reconnect() = GlassesService.reconnect(context)
    override fun reload(target: GlassesTarget?) = GlassesService.reload(context, target)
    override fun stop() = GlassesService.stop(context)
    override suspend fun awaitReleased() = GlassesService.awaitClosed()
    override fun disconnect() = GlassesService.disconnect(context)
    override fun hearInBackground() = GlassesService.hearInBackground(context)
}
