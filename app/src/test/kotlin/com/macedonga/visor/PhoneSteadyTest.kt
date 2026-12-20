package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.preferences.PhoneSteady
import com.macedonga.visor.domain.model.glasses.*
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.internal.managers.ApplicationComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Videos left over from an earlier run are finished before the glasses connect: what is known of the pair decides. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhoneSteadyTest {
    @Before fun keys() = FakeKeystore.install()

    private fun steadyFor(build: String?): Boolean {
        val app = ApplicationProvider.getApplicationContext<VisorApp>()
        fun graph() = EntryPointAccessors.fromApplication(app, Reach::class.java)
        val pem = java.io.File(javaClass.classLoader!!.getResource("backup-v3.6.1.key.txt")!!.toURI()).readBytes()
        graph().identities().save(IdentityBundle(pem, "AA:BB:CC:DD:EE:01", "S", "2026-12-20T00:00:00Z", "test", "unverified", null))
        graph().identities().choose("S")
        AppDisk.reopen()
        // The next start of the app, when the pair is known from the beginning.
        val manager = (app as GeneratedComponentManagerHolder).componentManager()
        ApplicationComponentManager::class.java.getDeclaredField("component").apply { isAccessible = true }.set(manager, null)
        val r = graph()
        assertEquals("S", r.connection().pair.value)
        if (build != null) r.lastSeen().record(GlassesState(target = GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:DD:EE:01"), "S"), info = DeviceInfo(build, "S")))
        return PhoneSteady(OwnDisk().stores, r.glassesSettings(), r.lastSeen(), r.connection()).on.value
    }

    @Test fun `on for glasses not known yet`() = assertTrue(steadyFor(null))
    @Test fun `on for a Gen 2`() = assertTrue(steadyFor("meta/glasses/greathammerhead:14/R/1:user/release-keys"))
    @Test fun `off for another model, before it connects`() = assertFalse(steadyFor("meta/glasses/hammerhead:14/R/1:user/release-keys"))
}
