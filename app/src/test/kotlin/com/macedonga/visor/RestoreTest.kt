package com.macedonga.visor

import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.domain.model.backup.BackupFile
import com.macedonga.visor.domain.model.backup.RestoreState
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RestoreTest {
    @Before fun keys() = FakeKeystore.install()
    private val r by lazy { EntryPointAccessors.fromApplication(ApplicationProvider.getApplicationContext<VisorApp>(), Reach::class.java) }
    private fun res(n: String) = javaClass.classLoader!!.getResource(n)!!

    private fun open(): JsonObject = runBlocking {
        val f = File.createTempFile("backup", ".json").apply { writeBytes(res("backup-v3.6.1.json").readBytes()) }
        val file = r.backups().read("file://${f.path}") as BackupFile.Encrypted
        r.backups().decrypt(file.envelope, "correct horse battery".toCharArray())
    }

    private fun restored(): Result<*> {
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            ShadowLooper.idleMainLooper()
            when (val s = r.backups().restore.value) {
                is RestoreState.Done -> return Result.success(s.backup)
                is RestoreState.Failed -> return Result.failure<Unit>(s.cause)
                RestoreState.Idle, is RestoreState.Running -> Unit
            }
            Thread.sleep(20)
        }
        error("the restore never ended")
    }

    @Test fun `a full backup from 3_6_1 comes back`() {
        r.backups().startRestore(open(), true)
        restored().getOrThrow()
        val b = runBlocking { r.identities().chosen() }!!
        assertEquals("TESTSERIAL", b.serial); assertEquals(res("backup-v3.6.1.key.txt").readText(), b.privateKeyPem.decodeToString())
        assertEquals("sk-test", r.assistant().config.value.apiKey); assertEquals("short answers", r.assistant().config.value.instructions)
        assertFalse(r.notifyChoice().enabled.value)
    }

    @Test fun `a damaged band key costs that band only`() {
        val o = open()
        val changed = Json.parseToJsonElement(
            """{"bands":[{"serial":"B","address":"AA:BB:CC:DD:EE:01","key":"%%%"},{"serial":"C","address":"AA:BB:CC:DD:EE:02","key":"AQI="}],"spotify":{"clientId":"after the bands"}}""",
        ).jsonObject
        r.backups().startRestore(JsonObject(o + ("credentials" to JsonObject(o.getValue("credentials").jsonObject + changed))), true)
        restored().getOrThrow()
        assertEquals(listOf("C"), r.bands().all.value.map { it.serial })
        assertEquals("after the bands", r.spotify().clientId)
    }
}
