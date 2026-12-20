package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.domain.model.backup.BackupFile
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RestoreTest {
    @Before fun keys() = FakeKeystore.install()
    private val r by lazy { EntryPointAccessors.fromApplication(ApplicationProvider.getApplicationContext<VisorApp>(), Reach::class.java) }
    private fun res(n: String) = javaClass.classLoader!!.getResource(n)!!

    private fun open(): JSONObject = runBlocking {
        val f = File.createTempFile("backup", ".json").apply { writeBytes(res("backup-v3.6.1.json").readBytes()) }
        val file = r.backups().read("file://${f.path}") as BackupFile.Encrypted
        r.backups().decrypt(file.envelope, "correct horse battery".toCharArray())
    }

    private fun restored(): Result<*> {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            r.backups().restored.value?.let { return it }
            Thread.sleep(20)
        }
        error("the restore never ended")
    }

    @Test fun `a full backup from 3_6_1 comes back`() {
        r.backups().startRestore(open(), true)
        restored().getOrThrow()
        val b = r.identities().chosen()!!
        assertEquals("TESTSERIAL", b.serial); assertEquals(res("backup-v3.6.1.key.txt").readText(), b.privateKeyPem.decodeToString())
        assertEquals("sk-test", r.assistant().config.value.apiKey); assertEquals("short answers", r.assistant().config.value.instructions)
        assertFalse(r.notifyChoice().enabled.value)
    }

    @Test fun `BUG 1 - a damaged band key fails the restore after the pairs are back`() {
        val o = open()
        o.getJSONObject("credentials").put("bands", JSONArray().put(JSONObject().put("serial", "B").put("address", "AA:BB:CC:DD:EE:01").put("key", "%%%")))
        r.backups().startRestore(o, true)
        val end = restored()
        assertTrue(end.isFailure)
    }
}
