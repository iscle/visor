package com.macedonga.visor

import android.os.Looper
import org.junit.Assert.fail
import org.robolectric.Shadows.shadowOf

/** Runs the main thread's work until [met], for at most half a minute: for what background threads hand back to it. */
fun until(what: String, met: () -> Boolean) {
    val end = System.nanoTime() + 30_000_000_000
    while (true) {
        shadowOf(Looper.getMainLooper()).idle()
        if (met()) return
        if (System.nanoTime() > end) fail("never came: $what")
        Thread.onSpinWait()
    }
}
