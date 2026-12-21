package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupTest {
    @Test fun `keys leave only with the passphrase`() {
        val app = ApplicationProvider.getApplicationContext<VisorApp>()
        val o = EntryPointAccessors.fromApplication(app, Reach::class.java)
        val b = o.backups()
        // plain backup: no keys
        o.assistant().update { it.copy(apiKey = "sk-secret", instructions = "short") }
        val plain = runBlocking { b.build() }; assertFalse(plain.toString().contains("sk-secret"))
        val full = runBlocking { b.build(includeKeys = true) }; assertTrue(full.toString().contains("sk-secret"))
    }
}
