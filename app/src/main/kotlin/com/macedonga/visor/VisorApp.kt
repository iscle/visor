package com.macedonga.visor

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.macedonga.visor.data.diagnostics.LogFeed
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.transport.FileTrace
import com.macedonga.visor.data.http.Http
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.kit.KitHost
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.data.update.Updates
import com.macedonga.visor.presentation.gallery.Images
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import javax.inject.Inject

/** Starts the log feed, so the event log records from the first moment, the update check, and the VDK. */
@HiltAndroidApp
class VisorApp : Application(), SingletonImageLoader.Factory {

    /** The saved settings. The files are read while Hilt builds the rest. */
    lateinit var stores: Stores

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        stores = Stores(base.filesDir, KeystoreSealer(alias = "visor.settings"))
    }

    @Inject
    lateinit var logFeed: LogFeed

    @Inject
    lateinit var updates: Updates

    @Inject
    lateinit var kit: KitHost

    override fun onCreate() {
        super.onCreate()
        // Debug builds keep every DataX message in files/datax.log.
        if (BuildConfig.DEBUG) DataXConnection.trace = FileTrace(File(filesDir, "datax.log"))
        Http.followNetwork(this)
        updates.start()
        kit.start()
    }

    override fun newImageLoader(context: Context): ImageLoader = Images.loader(context)
}
