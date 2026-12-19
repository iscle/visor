@file:OptIn(KitInternal::class)

package com.macedonga.visor.outside

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.macedonga.visor.data.kit.KitHost
import com.macedonga.visor.kit.protocol.KitInternal
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** What apps bind with the VDK's BIND action. */
@AndroidEntryPoint
class KitService : Service() {
    @Inject lateinit var host: KitHost

    override fun onBind(intent: Intent): IBinder = host.server
}
