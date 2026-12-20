package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.internal.managers.ApplicationComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

val visor: VisorApp get() = ApplicationProvider.getApplicationContext()

/** The app's graph as it is now. */
fun graph(): StoreReach = EntryPointAccessors.fromApplication(visor, StoreReach::class.java)

/**
 * What a new process finds: a new graph, which reads everything again from the disk. Ends [old]'s session with the
 * glasses, waits for what was still being written, and forgets what Android keeps of the files in memory. The only
 * test code that knows how settings are stored.
 */
fun restart(old: StoreReach): StoreReach {
    runBlocking { old.connection().stop() }
    Class.forName("android.app.QueuedWork").getDeclaredMethod("waitToFinish").apply { isAccessible = true }.invoke(null)
    val memory = Class.forName("android.app.ContextImpl").getDeclaredField("sSharedPrefsCache").apply { isAccessible = true }
    synchronized(memory.declaringClass) { memory.set(null, null) }
    // The app makes its graph again the next time one is asked for, for a screen too.
    val manager = (visor as GeneratedComponentManagerHolder).componentManager()
    ApplicationComponentManager::class.java.getDeclaredField("component").apply { isAccessible = true }.set(manager, null)
    return graph()
}

private const val PATIENCE_MS = 30_000L

/** The flow's first value that passes [pass]; fails when none comes. */
fun <T> StateFlow<T>.await(pass: (T) -> Boolean): T = runBlocking { withTimeout(PATIENCE_MS) { first(pass) } }
