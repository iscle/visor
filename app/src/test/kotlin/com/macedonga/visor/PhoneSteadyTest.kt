package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.preferences.PhoneSteady
import com.macedonga.visor.domain.model.glasses.*
import com.macedonga.visor.domain.model.glasses.PeerBuildInfo
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlinx.coroutines.runBlocking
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
        val pem = File(javaClass.classLoader!!.getResource("backup-v3.6.1.key.txt")!!.toURI()).readBytes()
        runBlocking { graph().identities().save(IdentityBundle(pem, "AA:BB:CC:DD:EE:01", "S", "2026-12-20T00:00:00Z", "test", "unverified", null)) }
        runBlocking { graph().identities().choose("S") }
        // The next start of the app, when the pair is known from the beginning.
        AppDisk.reopen()
        val r = graph()
        assertEquals("S", r.connection().pairSerial.value)
        if (build != null) r.lastSeen().record(GlassesState(target = GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:DD:EE:01"), "S"), buildInfo = PeerBuildInfo(build, "S")))
        return PhoneSteady(OwnDisk().stores, r.glassesSettings(), r.lastSeen(), r.connection(), testScopes()).on.value
    }

    @Test fun `on for glasses not known yet`() = assertTrue(steadyFor(null))
    @Test fun `on for a Gen 2`() = assertTrue(steadyFor("meta/glasses/greathammerhead:14/R/1:user/release-keys"))
    @Test fun `off for another model, before it connects`() = assertFalse(steadyFor("meta/glasses/hammerhead:14/R/1:user/release-keys"))
}
