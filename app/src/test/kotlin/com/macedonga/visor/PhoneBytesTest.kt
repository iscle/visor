package com.macedonga.visor

import android.Manifest.permission.*
import android.app.Application
import android.location.Location
import android.location.LocationManager
import android.provider.CallLog.Calls
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.account.DefaultLinkPromptRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.notifications.RecentChats
import com.macedonga.visor.data.notifications.TextReplies
import com.macedonga.visor.data.phone.CompanionDevice
import com.macedonga.visor.data.phone.LocationShare
import com.macedonga.visor.data.phone.PhoneCallControl
import com.macedonga.visor.data.phone.PhoneCalls
import com.macedonga.visor.data.phone.PhoneMessages
import com.macedonga.visor.data.phone.UserLocation
import com.macedonga.visor.data.proto.meta.communicate.LoadCallLogRequest
import com.macedonga.visor.entry.EntryComponents
import java.nio.ByteBuffer
import java.util.Locale
import javax.inject.Provider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the phone's own services answer, whole messages against recorded.txt: calls, texts, location. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PhoneBytesTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val log by lazy { DefaultEventLogRepository(app) }
    private val requests = DefaultRequestLogRepository()
    private val none = Provider<DefaultGlassesRepository> { error("no glasses in this test") }
    private fun allow(vararg p: String) = shadowOf(app).grantPermissions(*p)

    @Before
    fun locale() = Locale.setDefault(Locale.US)

    // --- calls ---

    private fun call(id: Long, name: String?, number: String?, type: Int, video: Boolean = false) = mapOf(
        Calls._ID to id, Calls.CACHED_NAME to name, Calls.NUMBER to number, Calls.TYPE to type, Calls.DATE to 1_700_000_000_000 + id, Calls.DURATION to 60L + id,
        Calls.FEATURES to if (video) Calls.FEATURES_VIDEO else 0, Calls.PHONE_ACCOUNT_ID to if (id == 7L) "sim1" else null,
    )

    private fun callLog() = Table.at("call_log") { _, _ ->
        listOf(
            call(7, "Ann", "+39333", Calls.INCOMING_TYPE, video = true), call(6, null, null, Calls.OUTGOING_TYPE), call(5, "", "", Calls.MISSED_TYPE),
            call(4, "V", "1", Calls.VOICEMAIL_TYPE), call(3, "R", "2", Calls.REJECTED_TYPE), call(2, "B", "3", Calls.BLOCKED_TYPE), call(1, "E", "4", Calls.ANSWERED_EXTERNALLY_TYPE),
        )
    }

    @Test
    fun `the call history, and without permission for it`() = lineTest { line ->
        val calls = PhoneCalls(app, requests, log, testScopes())
        fun load(provider: Int, count: Int = 0) = LoadCallLogRequest.parseFrom(Pb.int(1, provider.toLong()) + Pb.text(2, "r1") + Pb.int(3, count.toLong()))
        line.ask(calls, PhoneCalls.SVC, 1, Pb.text(1, "r0")); line.pinNext("calls sync refused")
        calls.loadCallLog(load(3), 1, line.mux); line.pinNext("calls recent refused")
        allow(READ_CALL_LOG); callLog()
        line.ask(calls, PhoneCalls.SVC, 1, Pb.text(1, "r0")); line.pinNext("calls sync")
        calls.loadCallLog(load(3), 1, line.mux); line.pinNext("calls recent")
        calls.loadCallLog(load(3, 2), 1, line.mux); line.pinNext("calls recent, two")
        calls.loadCallLog(load(2), 1, line.mux); line.pinNext("calls recent, another provider")
    }

    @Test
    @Suppress("DEPRECATION")
    fun `call control`() = lineTest { line ->
        val control = PhoneCallControl(app, CompanionDevice(app), requests, log)
        suspend fun ask(type: Int, payload: ByteArray = ByteArray(0)) = control.respond(message(0x8001, 70, type, payload), line.mux)
        for ((type, name) in listOf(6 to "engine", 13 to "errors", 22 to "service")) { ask(type); line.pinNext("call control $name") }
        val phone = shadowOf(app.getSystemService(TelephonyManager::class.java))
        ask(3); line.pinNext("call state refused")
        allow(READ_PHONE_STATE)
        for (state in listOf(TelephonyManager.CALL_STATE_IDLE, TelephonyManager.CALL_STATE_RINGING, TelephonyManager.CALL_STATE_OFFHOOK)) {
            phone.setCallState(state); ask(3); line.pinNext("call state $state")
        }
        fun out(provider: Int, callee: String) = Pb.int(1, provider.toLong()) + Pb.text(2, callee) + Pb.text(7, "r1")
        ask(4, out(3, "+39333")); line.pinNext("call out refused")
        ask(4, out(1, "x")); line.pinNext("call out, another provider")
        allow(CALL_PHONE)
        ask(4, out(3, "")); line.pinNext("call out, no number")
        ask(4, out(3, "+39333")); line.pinNext("call out started")
        fun take(provider: Int) = Pb.int(1, provider.toLong()) + Pb.text(2, "r2")
        ask(38, take(3)); line.pinNext("call answer refused")
        allow(ANSWER_PHONE_CALLS); phone.setCallState(TelephonyManager.CALL_STATE_RINGING)
        ask(38, take(3)); line.pinNext("call answer")
        ask(59, Pb.text(1, "r3")); line.pinNext("call health", "6" to isNow(1000), "7" to isNow(1000))
    }

    // --- texts ---

    private fun messages(glasses: Provider<DefaultGlassesRepository> = none, recent: RecentChats = RecentChats()) =
        PhoneMessages(app, requests, log, TextReplies(), PhoneCalls(app, requests, log, testScopes()), PhoneCallControl(app, CompanionDevice(app), requests, log), recent, DefaultLinkPromptRepository(app, EntryComponents(app), log), glasses, testScopes())

    private fun threads(chunked: Boolean = false, count: Int = 0) = Pb.int(1, 3) + Pb.text(2, "r1") + Pb.int(3, count.toLong()) + Pb.int(5, if (chunked) 1 else 0)
    private fun thread(key: String, chunked: Boolean = false, vararg numbers: String) =
        Pb.int(1, 3) + Pb.text(2, "r2") + Pb.text(4, key) + Pb.int(8, if (chunked) 1 else 0) + numbers.fold(ByteArray(0)) { out, n -> out + Pb.text(9, n) }

    private fun texts(body: String = "Hi \u00e9") {
        allow(READ_SMS)
        Table.at("mms-sms") { uri, _ ->
            if ("canonical-addresses" in uri.path!!) listOf(mapOf("_id" to 1L, "address" to "+16505551234"), mapOf("_id" to 2L, "address" to "ACME"))
            else listOf(
                mapOf("_id" to 11L, "date" to 1_700_000_000_000, "recipient_ids" to "1", "snippet" to "Hi", "message_count" to 2),
                mapOf("_id" to 12L, "date" to 1_700_000_001_000, "recipient_ids" to "1 2", "snippet" to "", "message_count" to 1),
                mapOf("_id" to 13L, "date" to 0L, "recipient_ids" to "1", "snippet" to "empty", "message_count" to 0),
            )
        }
        Table.at("sms") { _, args ->
            if (args != listOf("11")) emptyList()
            else (1..7).map { mapOf("_id" to it.toLong(), "address" to "+1650", "body" to body, "date" to 1_700_000_000_000 - it, "type" to it) }
        }
        Table.at("mms") { uri, args ->
            when {
                uri.path == "/part" -> listOf(mapOf("ct" to "application/smil"), mapOf("ct" to "text/plain", "text" to "pic"), mapOf("ct" to "image/jpeg"))
                uri.path!!.endsWith("/addr") -> listOf(mapOf("address" to "insert-address-token", "type" to 137), mapOf("address" to "+1777", "type" to 137), mapOf("address" to "+1888", "type" to 151))
                args == listOf("12") || args == listOf("11") -> listOf(mapOf("_id" to 21L, "date" to 1_700_000_000L, "msg_box" to 1), mapOf("_id" to 22L, "date" to 1_600_000_000L, "msg_box" to 2))
                else -> emptyList()
            }
        }
    }

    @Test
    fun `texts without permission`() = lineTest { line ->
        val service = messages()
        line.ask(service, 70, 1, threads()); line.pinNext("texts refused")
        line.ask(service, 70, 2, thread("11")); line.pinNext("text thread refused")
        fun send(vararg to: String, text: String = "yes") = Pb.int(1, 3) + Pb.text(2, "r3") + Pb.text(3, "11") + Pb.text(4, text) + to.fold(ByteArray(0)) { out, n -> out + Pb.text(7, n) }
        line.ask(service, 70, 8, send("+1650")); line.pinNext("text send refused")
        line.ask(service, 70, 8, send("+1650", text = " ")); line.pinNext("text send, empty")
        allow(SEND_SMS)
        line.ask(service, 70, 8, send("+1650", "+1651")); line.pinNext("text send, a group")
    }

    @Test
    fun `the threads and one thread's messages`() = lineTest { line ->
        texts(); val service = messages()
        line.ask(service, 70, 1, threads()); line.pinNext("texts", "3" to isNow(1000))
        line.ask(service, 70, 1, threads(count = 1)); line.pinNext("texts, one", "3" to isNow(1000))
        line.ask(service, 70, 2, thread("11")); line.pinNext("text thread")
        line.ask(service, 70, 2, thread("99")); line.pinNext("text thread, empty")
    }

    @Test
    fun `a chat the store does not hold comes from its notifications`() = lineTest { line ->
        texts()
        val recent = RecentChats().apply {
            remember("g1", "Friends", true, listOf("+1999", "+1998"), listOf(RecentChats.Message("yo", "Ann", "+1999", 1_700_000_005_000, false), RecentChats.Message("me", "", "", 1_700_000_004_000, true)))
            remember("one", "Bob", false, emptyList(), listOf(RecentChats.Message("hey", "Bob", "", 5, false)))
        }
        val service = messages(recent = recent)
        line.ask(service, 70, 1, threads()); line.pinNext("texts with chats", "3" to isNow(1000))
        line.ask(service, 70, 2, thread("g1")); line.pinNext("text thread from notifications")
    }

    @Test
    fun `a reply over 1000 bytes goes in pieces`() = lineTest { line ->
        texts("x".repeat(300)); val service = messages()
        line.ask(service, 70, 2, thread("11", chunked = true))
        val first = line.next().also { it.pinned("text piece 0") }
        val count = ByteBuffer.wrap(first.payload).getInt(48).also { assertTrue(it > 2) }
        for (i in 1 until count) line.pinNext("text piece $i")
    }

    @Test
    fun `WhatsApp's own requests from a Display`() = lineTest { line ->
        val (glasses, _) = connected(line); val service = messages({ glasses })
        val intent = Pb.text(1, "c1") + Pb.text(2, "s1") + Pb.int(3, 1) + Pb.int(4, 255)
        line.ask(service, 70, 1, Pb.text(1, "q1") + Pb.int(2, 28) + Pb.bytes(3, intent)); line.pinNext("whatsapp migration", "4.3" to ::isUuidText)
        line.ask(service, 70, 1, Pb.text(1, "q1") + Pb.int(2, 5)); line.pinNext("whatsapp refused")
        line.ask(service, 70, 16, Pb.text(1, "q1") + Pb.int(2, 28)); line.pinNext("whatsapp refused, type 16")
    }

    @Test
    fun `an account to link, by the messages service`() = lineTest { line ->
        val service = messages()
        line.ask(service, 70, 28, Pb.int(1, 1) + Pb.text(2, "r5") + Pb.int(4, 1)); line.pinNext("link prompt shown")
        line.ask(service, 70, 28, Pb.int(1, 5) + Pb.text(2, "r5")); line.pinNext("link prompt, unknown provider")
    }

    // --- location ---

    private val location get() = app.getSystemService(LocationManager::class.java)
    private fun fix(full: Boolean, at: Long) = Location(LocationManager.GPS_PROVIDER).apply {
        latitude = 45.5; longitude = -9.25; time = at
        if (full) { accuracy = 3f; altitude = 120.5; verticalAccuracyMeters = 4f; bearing = 270f; bearingAccuracyDegrees = 5f; speed = 1.5f; speedAccuracyMetersPerSecond = .5f }
    }

    @Test
    fun `where the phone is, once`() = lineTest { line ->
        val service = UserLocation(app, log)
        suspend fun ask(name: String, vararg random: Pair<String, (ByteArray) -> Boolean>) { line.ask(service, UserLocation.SVC, 30); line.pinNext("location once $name", *random) }
        ask("refused")
        allow(ACCESS_FINE_LOCATION); shadowOf(location).setLocationEnabled(false); ask("off")
        shadowOf(location).setLocationEnabled(true); location.allProviders.forEach { shadowOf(location).setProviderEnabled(it, false) }; ask("no provider")
        shadowOf(location).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        for (full in listOf(false, true)) {
            shadowOf(location).setLastKnownLocation(LocationManager.GPS_PROVIDER, fix(full, System.currentTimeMillis()))
            ask(if (full) "full" else "bare", "2" to isNow(1000))
        }
    }

    @Test
    fun `fixes for the Display and for other glasses`() {
        for (build in listOf(DISPLAY_BUILD, OTHER_BUILD)) lineTest { line ->
            val who = if (build == DISPLAY_BUILD) "display" else "others"
            val (glasses, _) = connected(line, build); val service = LocationShare(app, requests, { glasses }, log, testScopes())
            shadowOf(app).denyPermissions(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
            line.ask(service, LocationShare.SVC, 3, channel = 0x8001); line.pinNext("location refused, $who")
            allow(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
            location.allProviders.forEach { shadowOf(location).setProviderEnabled(it, false) }
            line.ask(service, LocationShare.SVC, 3, channel = 0x8002); line.pinNext("location, no provider, $who")
            shadowOf(location).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            for ((i, full) in listOf(false, true).withIndex()) {
                shadowOf(location).setLastKnownLocation(LocationManager.GPS_PROVIDER, fix(full, 1_700_000_000_123))
                line.ask(service, LocationShare.SVC, 3, channel = 0x8003 + i); line.pinNext("location full=$full, $who")
                line.ask(service, LocationShare.SVC, 5, channel = 0x8003 + i)
            }
        }
    }
}
