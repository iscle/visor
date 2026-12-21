package com.macedonga.visor

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.macedonga.visor.data.diagnostics.LogFeed
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.transport.FileTrace
import com.macedonga.visor.data.http.Http
import com.macedonga.visor.data.kit.KitHost
import com.macedonga.visor.data.update.DefaultUpdateRepository
import com.macedonga.visor.di.ApplicationScope
import com.macedonga.visor.presentation.gallery.Images
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Starts the log feed, so the event log records from the first moment, the update check, and the VDK. */
@HiltAndroidApp
class VisorApp : Application(), SingletonImageLoader.Factory {

    @Inject
    lateinit var logFeed: LogFeed

    // Built off the main thread: making them reads saved settings, which waits on the disk.
    @Inject
    lateinit var updates: Lazy<DefaultUpdateRepository>

    @Inject
    lateinit var kit: Lazy<KitHost>

    @Inject
    @ApplicationScope
    lateinit var lasting: CoroutineScope

    @Inject
    lateinit var http: Http

    override fun onCreate() {
        super.onCreate()
        // Debug builds keep every DataX message in files/datax.log.
        if (BuildConfig.DEBUG) DataXConnection.trace = FileTrace(File(filesDir, "datax.log"))
        http.followNetwork()
        lasting.launch(Dispatchers.IO) {
            updates.get().start()
            kit.get().start()
        }
    }

    override fun newImageLoader(context: Context): ImageLoader = Images(context).loader()
}
