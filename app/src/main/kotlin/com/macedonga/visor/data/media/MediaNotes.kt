package com.macedonga.visor.data.media

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.macedonga.visor.util.wifiIsOn
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** The import's status lines for the event log, and when it last said anything. */
@Singleton
class MediaNotes @Inject constructor(@ApplicationContext private val context: Context) {
    private val _lines = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Every status line, for the event log. */
    val lines: SharedFlow<String> = _lines.asSharedFlow()

    /** When the import last said or received anything, in monotonic milliseconds. */
    @Volatile
    var lastProgress = 0L
        private set

    /** A line that also counts as progress. */
    fun say(text: String) {
        progressed()
        _lines.tryEmit(text)
    }

    /** A line that does not count as progress. */
    fun note(text: String) {
        _lines.tryEmit(text)
    }

    fun progressed() {
        lastProgress = now()
    }

    /** What Android has granted that Wi-Fi Direct and the session over it can need, for the event log. */
    fun grants(): String {
        val wanted = listOf(
            "NEARBY_WIFI_DEVICES",
            "ACCESS_LOCAL_NETWORK",
            "ACCESS_FINE_LOCATION",
            "BLUETOOTH_CONNECT",
        )
        val states = wanted.joinToString(", ") { name ->
            val granted =
                context.checkSelfPermission("android.permission.$name") == PackageManager.PERMISSION_GRANTED
            "$name ${if (granted) "yes" else "NO"}"
        }
        return "Android ${Build.VERSION.SDK_INT}, Wi-Fi ${if (context.wifiIsOn()) "on" else "off"}: $states"
    }

    companion object {
        fun now() = System.nanoTime() / 1_000_000
    }
}
