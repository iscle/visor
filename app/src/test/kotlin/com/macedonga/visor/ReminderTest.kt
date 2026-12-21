package com.macedonga.visor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.smartglasses.tar.CreateTARResponse
import com.macedonga.visor.data.proto.meta.smartglasses.tar.Result
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TAR
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TARAlertResponse
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TARSyncRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.createTARRequest
import com.macedonga.visor.data.proto.meta.smartglasses.tar.tAR
import com.macedonga.visor.data.proto.meta.smartglasses.tar.tARAlertResponse
import com.macedonga.visor.data.proto.meta.smartglasses.tar.tARDateTrigger
import com.macedonga.visor.data.reminders.DefaultReminderRepository
import com.macedonga.visor.data.reminders.MetaReminders
import com.macedonga.visor.data.reminders.ReminderBell
import com.macedonga.visor.data.reminders.ReminderServer
import com.macedonga.visor.data.reminders.toTar
import com.macedonga.visor.domain.model.assistant.Reminder
import com.macedonga.visor.domain.model.assistant.ReminderSync
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** DefaultReminderRepository: what goes to the glasses with the timers, what the glasses may do with them, and Meta's copy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
@OptIn(ExperimentalStdlibApi::class)
class ReminderTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val log by lazy { DefaultEventLogRepository(app) }
    private val soon = System.currentTimeMillis() + 3_600_000L

    /** Meta, writing down what it was asked; [down] while it cannot be reached. */
    private class FakeMeta : ReminderServer {
        val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
        @Volatile var down = false
        // Held, a create waits for it: what the phone does meanwhile.
        @Volatile var hold: CountDownLatch? = null
        private fun ask(what: String): Boolean {
            if (down) throw IOException("offline")
            if (what.startsWith("create")) hold?.await()
            asked += what
            return true
        }
        override fun signedIn() = true
        override suspend fun create(r: Reminder) = ask("create ${r.title}")
        override suspend fun update(r: Reminder) = ask("update ${r.title}")
        override suspend fun delete(ids: List<String>) = ask("delete ${ids.size}")
    }

    private class FakeBell : ReminderBell {
        val set: MutableSet<String> = Collections.synchronizedSet(HashSet())
        override fun schedule(r: Reminder) { set += r.id }
        override fun exact() = true
        override fun cancel(id: String) { set -= id }
    }

    private fun timers() = Timers(Files.createTempDirectory("tar").resolve("timers.json").toFile())

    private suspend fun until(what: String, ok: () -> Boolean) {
        withTimeoutOrNull(5_000) { while (!ok()) delay(10) }
        assertTrue(what, ok())
    }

    @Test fun `a reminder is a TAR the way Meta's app hands it over`() {
        val r = Reminder("6f0c1e2a-0000-4000-8000-000000000001", "Call Anna", at = 1_767_225_600_000, createdAt = 1_767_200_000_000, modifiedAt = 1_767_200_000_001)
        // id, type REMINDER (0, sent: it is set), created, modified, source app {}, title, date trigger.
        assertEquals(
            "0a2436663063316532612d303030302d343030302d383030302d303030303030303030303031" + "1000" + "188090d0aab733" + "208190d0aab733" + "2a021200" +
                "320943616c6c20416e6e61" + "a206070880d0eab6b733",
            r.toTar().toByteArray().toHexString(),
        )
        assertFalse("no time, no trigger", r.copy(at = null).toTar().hasDate())
    }

    @Test fun `Meta's variables, as its app sends them`() {
        val r = Reminder("id-1", "Buy milk", at = 1_767_225_600_000, createdAt = 1, modifiedAt = 1)
        assertEquals("""{"title":"Buy milk","trigger_type":"DATE","trigger_timestamp_ms":"1767225600000","reminder_id":"id-1"}""", MetaReminders.createVariables(r).toString())
        assertEquals("""{"title":"Buy milk","trigger_type":"UNSCHEDULED","reminder_id":"id-1"}""", MetaReminders.createVariables(r.copy(at = null)).toString())
        assertEquals("""{"reminder_id":"id-1","datetime":"1767225600000","title":"Buy milk","trigger_type":"DATE"}""", MetaReminders.updateVariables(r).toString())
        assertEquals("""{"reminder_ids":["a","b"]}""", MetaReminders.deleteVariables(listOf("a", "b")).toString())
    }

    @Test fun `a reminder set goes to the glasses with their timers, and rings on the phone`() = lineTest { line ->
        val (glasses, _) = connected(line)
        var reminders: DefaultReminderRepository? = null
        val timers = Timers(Files.createTempDirectory("tar").resolve("timers.json").toFile()) { reminders!! }
        val bell = FakeBell()
        reminders = DefaultReminderRepository(glasses, FakeMeta(), bell, timers, log, OwnDisk().stores, testScopes())
        val r = reminders.add(" Call Anna ", soon)
        val sync = line.nextFor(53210)
        assertEquals(1100, sync.type)
        val tar = TARSyncRequest.parseFrom(sync.payload).tarsList.single()
        assertEquals(listOf(r.id, "Call Anna", soon), listOf(tar.id, tar.title, tar.date.triggerTimestampMs))
        assertEquals(TAR.Type.REMINDER, tar.type)
        assertEquals(setOf(r.id), bell.set)

        // Rung on the glasses and let go: kept as dismissed, not sent again.
        reminders.edit(r.id, "Call Anna", System.currentTimeMillis() - 1)
        line.nextFor(53210)
        line.ask(timers, 53210, 9, tARAlertResponse { type = TAR.Type.REMINDER; tarId = r.id; status = TARAlertResponse.Status.DISMISSED }.toByteArray())
        assertNotNull(reminders.reminders.value.single().dismissedAt)
        assertNull("let go, it shows no more", reminders.rang(r.id))
        assertEquals(emptySet<String>(), bell.set)
    }

    @Test fun `the glasses may not make a reminder, as with Meta's app`() = lineTest { line ->
        connected(line)
        val timers = timers()
        line.ask(timers, 53210, 1, createTARRequest { object_ = tAR { type = TAR.Type.REMINDER; title = "x" } }.toByteArray())
        val answer = line.next()
        assertEquals(2, answer.type)
        assertEquals(10, CreateTARResponse.parseFrom(answer.payload).result.failure.codeValue)
        // A timer still may.
        line.ask(timers, 53210, 1, createTARRequest { object_ = tAR { type = TAR.Type.TIMER; title = "t" } }.toByteArray())
        assertTrue(CreateTARResponse.parseFrom(line.next().payload).result.hasSuccess())
    }

    @Test fun `Meta's copy follows each change, and waits while Meta is away`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val meta = FakeMeta()
        val reminders = DefaultReminderRepository(glasses, meta, FakeBell(), timers(), log, OwnDisk().stores, testScopes())
        val a = reminders.add("A", soon)
        until("made on Meta") { meta.asked == listOf("create A") }
        reminders.edit(a.id, "A2", null)
        until("changed there") { meta.asked.last() == "update A2" }
        assertEquals(ReminderSync.SAVED, reminders.sync.value)

        meta.down = true
        val b = reminders.add("B", null)
        until("waiting") { reminders.sync.value == ReminderSync.WAITING }
        meta.down = false
        reminders.setDone(a.id, true)
        delay(100)
        assertEquals("being done is not Meta's to know", 2, meta.asked.size)
        reminders.edit(a.id, "A3", null)
        until("both went when Meta came back") { meta.asked.takeLast(2) == listOf("update A3", "create B") }
        until("saved") { reminders.sync.value == ReminderSync.SAVED }

        reminders.delete(b.id)
        until("deleted there, then here") { meta.asked.last() == "delete 1" && reminders.reminders.value.map { it.title } == listOf("A3") }

        // Off: nothing goes, and one Meta never had is gone at once.
        reminders.setOnMeta(false)
        val c = reminders.add("C", null)
        reminders.delete(c.id)
        until("gone") { reminders.reminders.value.none { it.id == c.id } }
        delay(100)
        // create A, update A2, update A3 and create B once Meta was back, delete B.
        assertEquals(5, meta.asked.size)
        assertEquals(ReminderSync.OFF, reminders.sync.value)
    }

    @Test fun `a reminder deleted while Meta makes it is deleted there too`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val meta = FakeMeta().apply { hold = CountDownLatch(1) }
        val reminders = DefaultReminderRepository(glasses, meta, FakeBell(), timers(), log, OwnDisk().stores, testScopes())
        val d = reminders.add("D", soon)
        delay(100)
        reminders.delete(d.id)
        meta.hold!!.countDown()
        until("made, then deleted") { meta.asked == listOf("create D", "delete 1") }
        until("and gone here") { reminders.reminders.value.isEmpty() }
        assertEquals(ReminderSync.SAVED, reminders.sync.value)
    }

    @Test fun `with no Meta login nothing is sent`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val meta = object : ReminderServer by FakeMeta() { override fun signedIn() = false }
        val reminders = DefaultReminderRepository(glasses, meta, FakeBell(), timers(), log, OwnDisk().stores, testScopes())
        reminders.add("E", soon)
        until("asks to sign in") { reminders.sync.value == ReminderSync.NO_ACCOUNT }
        assertTrue(reminders.reminders.value.single().unsent)
    }

    @Test fun `allowed to ring on the minute, every alarm to come is set again`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val bell = FakeBell()
        val reminders = DefaultReminderRepository(glasses, FakeMeta(), bell, timers(), log, OwnDisk().stores, testScopes())
        val ahead = reminders.add("ahead", soon)
        reminders.add("past", System.currentTimeMillis() - 60_000)
        bell.set.clear()
        reminders.ring()
        assertEquals(setOf(ahead.id), bell.set)
    }

    @Test fun `only reminders due from a minute ago to a week ahead go to the glasses`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val reminders = DefaultReminderRepository(glasses, FakeMeta(), FakeBell(), timers(), log, OwnDisk().stores, testScopes())
        val now = System.currentTimeMillis()
        val soon = reminders.add("soon", now + 3_600_000L)
        val justRang = reminders.add("just rang", now - 30_000)
        reminders.add("long rang", now - 120_000)
        reminders.add("next week", now + 8 * 24 * 3_600_000L)
        reminders.add("no time", null)
        assertEquals(setOf(soon.id, justRang.id), reminders.tars(now).map { it.id }.toSet())
    }

    @Test fun `a timer that rang over a minute ago is let go, one that just rang is kept`() = lineTest { line ->
        connected(line)
        val timers = timers()
        val now = System.currentTimeMillis()
        for ((id, at) in listOf("old" to now - 120_000, "new" to now - 30_000)) {
            line.ask(timers, 53210, 1, createTARRequest { object_ = tAR { this.id = id; type = TAR.Type.ALARM; date = tARDateTrigger { triggerTimestampMs = at } } }.toByteArray())
            line.next(); line.nextFor(53210)
        }
        line.ask(timers, 53210, 10)
        line.next()
        assertEquals(listOf("new"), TARSyncRequest.parseFrom(line.nextFor(53210).payload).tarsList.map { it.id })
    }

    @Test fun `ids and titles are cut as Meta's app cuts them, where a character starts`() = lineTest { line ->
        connected(line)
        val timers = timers()
        val id = "a" + "é".repeat(70)
        line.ask(timers, 53210, 1, createTARRequest { object_ = tAR { this.id = id; type = TAR.Type.TIMER; title = "x" + "€".repeat(100) } }.toByteArray())
        line.next()
        val sent = TARSyncRequest.parseFrom(line.nextFor(53210).payload).tarsList.single()
        assertEquals("a" + "é".repeat(63), sent.id)
        assertEquals("x" + "€".repeat(84), sent.title)
    }

    @Test fun `a request the glasses' service cannot read is answered with its error, as Meta's app does`() = lineTest { line ->
        connected(line)
        val timers = timers()
        val broken = byteArrayOf(0x0a, 0x05, 0x01)
        // Create, update, delete and query, then a sync on demand: the answer type and the error code.
        for ((type, code) in listOf(1 to 3, 3 to 4, 5 to 8, 7 to 5, 10 to 0)) {
            line.ask(timers, 53210, type, broken)
            val answer = line.next()
            assertEquals(type + 1, answer.type)
            val result = Result.parseFrom(Pb.read(answer.payload).getValue(1).single() as ByteArray)
            assertTrue(result.hasFailure())
            assertEquals("type $type", code, result.failure.codeValue)
        }
    }
}
