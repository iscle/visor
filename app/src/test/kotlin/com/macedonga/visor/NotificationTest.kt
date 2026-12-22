package com.macedonga.visor

import android.R
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Process
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.notifications.DefaultNotifyAppRepository
import com.macedonga.visor.data.notifications.GlassesNotification
import com.macedonga.visor.data.notifications.NotificationMirror
import com.macedonga.visor.data.notifications.RecentChats
import com.macedonga.visor.data.notifications.TextReplies
import com.macedonga.visor.entry.MirrorListener
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowTelephony
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

private const val SMS_APP = "com.example.texts"

/**
 * Notifications on their way to the glasses. Without a link nothing is sent, so the bytes are checked on
 * GlassesNotification and the listener by what it keeps: the chats, the texts and the apps seen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationTest {
    private val app by lazy { ApplicationProvider.getApplicationContext<VisorApp>() }
    private val reach by lazy { EntryPointAccessors.fromApplication(app, AppReach::class.java) }
    private val listener by lazy { Robolectric.buildService(MirrorListener::class.java).create().get().also { it.onListenerConnected() } }
    private val seen get() = reach.theNotifyApps().seen.value.keys

    @Before fun phone() {
        FakeKeystore.install()
        ShadowTelephony.ShadowSms.setDefaultSmsPackage(SMS_APP)
    }

    // ---- The bytes ----

    private fun note(provider: Int, type: Int = GlassesNotification.TYPE_INCOMING_MESSAGE, group: Boolean = false, icon: ByteArray? = null) = GlassesNotification(
        key = "0|app|7", pkg = "com.app", appName = "App", title = "Ada", text = "Hello", postTime = 1_700_000_000_123, type = type, provider = provider,
        sender = "Ada L", senderId = "+15550100", threadId = "42", isGroup = group, groupName = if (group) "Friends" else "",
        actions = listOf("Reply", "Mute"), icon = icon, importance = 4, flags = 16, category = "msg", channel = "chat", uuid = "U-1",
    )

    private fun data(n: GlassesNotification): Wire.Fields {
        val chunk = Wire.parse(n.envelope())
        assertEquals(listOf(1, 2, 3, 4), chunk.fieldNumbers())
        assertEquals(0L to 1L, chunk.varint(2) to chunk.varint(3))
        assertEquals(36, chunk.text(1).length)
        return Wire.parse(chunk.bytes(4))
    }

    private fun Wire.Fields.text(field: Int) = bytes(field).decodeToString()

    @Test fun `the common part`() {
        val d = data(note(GlassesNotification.PROVIDER_NATIVE, icon = byteArrayOf(1, 2)))
        // As the Meta app sends a message: no push id, the uuid's hash, the default presentation left out.
        assertEquals(listOf(1, 2, 3, 4, 5, 7, 8, 9, 10, 13, 16, 19, 20), d.fieldNumbers())
        assertEquals(listOf("0|app|7", "Ada", "Hello", "com.app", "U-1"), listOf(1, 3, 4, 5, 20).map { d.text(it) })
        assertEquals(listOf(1L, 4L, 3L), listOf(2, 10, 16).map { d.varint(it) })
        assertEquals("U-1".hashCode(), d.varint(19).toInt())
        assertEquals(1_700_000_000L to 123_000_000L, Wire.parse(d.bytes(7)).run { varint(1) to varint(2) })
        assertEquals(listOf("Reply" to 0L, "Mute" to 1L), d.repeatedBytes(8).map { Wire.parse(it).run { text(1) to varint(2) } })
        assertArrayEquals(byteArrayOf(1, 2), d.bytes(9))
    }

    @Test fun `a text is native, with its sender and the SMS thread`() {
        val x = Wire.parse(data(note(GlassesNotification.PROVIDER_NATIVE)).bytes(13))
        // No senderPhoneNumber: the Meta app names the sender by senderID alone.
        assertEquals(listOf(7, 8, 11, 12, 16), x.fieldNumbers())
        assertEquals(listOf("42", "Ada L", "+15550100", "Ada L"), listOf(7, 8, 11, 12).map { x.text(it) })
        assertEquals(1L, x.varint(16))
        // A group goes by its name, its sender still by theirs; no thread falls back to the key.
        val group = Wire.parse(data(note(GlassesNotification.PROVIDER_NATIVE, group = true).copy(threadId = "", senderId = "")).bytes(13))
        assertEquals(listOf(7, 8, 12, 15, 16), group.fieldNumbers())
        assertEquals(1L, group.varint(15))
        assertEquals(listOf("0|app|7", "Friends", "Ada L"), listOf(7, 8, 12).map { group.text(it) })
        assertEquals(3, GlassesNotification.PROVIDER_NATIVE)
    }

    /** Private, and only a live Display link would send it: the Messages app drops a text under any other id. */
    @Test fun `each provider goes under the app id the glasses gate on`() {
        val ids = NotificationMirror::class.java.getDeclaredField("APP_IDS").apply { isAccessible = true }.get(null)
        assertEquals(mapOf(1 to "com.facebook.messenger", 2 to "com.whatsapp", 3 to "com.android.sms", 4 to "com.instagram"), ids)
    }

    @Test fun `chat apps carry who, where and which app`() {
        val whatsapp = Wire.parse(data(note(GlassesNotification.PROVIDER_WHATSAPP)).bytes(12))
        // 9 is the explicit TEXT type, 0 but present.
        assertEquals(listOf(2, 9, 11, 12, 13, 14, 15, 17), whatsapp.fieldNumbers())
        assertEquals(listOf("42", "+15550100", "Ada L", "Ada L", "0|app|7"), listOf(2, 12, 13, 14, 15).map { whatsapp.text(it) })
        assertEquals(listOf(0L, 1L, 1_700_000_000_123L), listOf(9, 11, 17).map { whatsapp.varint(it) })
        val messenger = Wire.parse(data(note(GlassesNotification.PROVIDER_MESSENGER, group = true)).bytes(12))
        assertEquals(listOf(1, 2, 9, 10, 12, 13, 14, 15, 17), messenger.fieldNumbers())
        assertEquals(listOf("Friends", "Ada L", "Friends"), listOf(1, 13, 14).map { messenger.text(it) })
        val instagram = data(note(GlassesNotification.PROVIDER_INSTAGRAM))
        assertEquals(4L, instagram.varint(16))
        assertFalse(Wire.parse(instagram.bytes(12)).has(11))
    }

    @Test fun `a group chat is titled by its name, a one-to-one by its sender`() {
        assertEquals("Friends", NotificationMirror.chatTitle(group = true, conversation = "Friends", sender = "Ada"))
        assertEquals("Ada", NotificationMirror.chatTitle(group = true, conversation = " ", sender = "Ada"))
        assertEquals("Ada", NotificationMirror.chatTitle(group = false, conversation = "Ada and me", sender = "Ada"))
    }

    @Test fun `any other app is mirrored with its channel`() {
        val d = data(note(GlassesNotification.PROVIDER_MIRRORED, GlassesNotification.TYPE_MIRRORED))
        assertFalse(d.has(12) || d.has(13))
        assertEquals(14L to 8L, d.varint(2) to d.varint(16))
        val x = Wire.parse(d.bytes(14))
        assertEquals(listOf(1, 2, 3, 4, 6), x.fieldNumbers())
        assertEquals(listOf("App", "msg", "0|app|7", "chat"), listOf(1, 3, 4, 6).map { x.text(it) })
        assertEquals(16L, x.varint(2))
    }

    @Test fun `a removal names key and provider, with a hash of its own`() {
        val r = Wire.parse(GlassesNotification.removal("0|app|7", 3, 42))
        assertEquals(listOf(1, 2, 5), r.fieldNumbers())
        assertEquals(Triple("0|app|7", 3L, 42L), Triple(r.text(1), r.varint(2), r.varint(5)))
        // Each removal's own, as the Meta app's.
        assertNotEquals(Wire.parse(GlassesNotification.removal("k", 3)).varint(5), Wire.parse(GlassesNotification.removal("k", 3)).varint(5))
        assertEquals(Triple(46, 1, 1022), Triple(GlassesNotification.SVC, GlassesNotification.MT_UPSERT_CHUNK, GlassesNotification.MT_REMOVE))
    }

    // ---- The listener ----

    private val me = Person.Builder().setName("Me").setKey("me").build()
    private fun person(name: String, uri: String? = null) = Person.Builder().setName(name).setUri(uri).build()

    private fun style(vararg messages: Triple<String, Long, Person?>, group: String? = null) = Notification.MessagingStyle(me).also { s ->
        messages.forEach { (text, time, from) -> s.addMessage(text, time, from) }
        if (group != null) s.setConversationTitle(group).setGroupConversation(true)
    }

    private fun post(pkg: String, id: Int, time: Long = id.toLong(), build: Notification.Builder.() -> Unit) =
        @Suppress("DEPRECATION")
        StatusBarNotification(pkg, pkg, id, null, 10_000, 0, 0, Notification.Builder(app, "c").setSmallIcon(R.drawable.ic_dialog_info).apply(build).build(), Process.myUserHandle(), time)

    private fun plain(pkg: String, id: Int, title: String? = "T", text: String? = "x") = post(pkg, id) { setContentTitle(title).setContentText(text) }

    private fun ranking(key: String? = null, importance: Int = NotificationManager.IMPORTANCE_DEFAULT): RankingMap {
        val r = Ranking()
        if (key != null) {
            ReflectionHelpers.setField(r, "mKey", key)
            ReflectionHelpers.setField(r, "mImportance", importance)
        }
        return ReflectionHelpers.callConstructor(RankingMap::class.java, ClassParameter.from(Array<Ranking>::class.java, if (key == null) emptyArray() else arrayOf(r)))
    }

    private fun reply() = Notification.Action.Builder(null, "Reply", PendingIntent.getBroadcast(app, 1, Intent("test.REPLY"), PendingIntent.FLAG_MUTABLE))
        .addRemoteInput(RemoteInput.Builder("answer").build()).setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).build()

    /** Posts [last], which the listener takes, after the rest: they run in order, so the rest are done when it shows. */
    private fun postAll(vararg notes: Pair<StatusBarNotification, RankingMap>) {
        notes.forEach { (n, r) -> listener.onNotificationPosted(n, r) }
        listener.onNotificationPosted(plain("com.instagram.android", 99), ranking())
        until("the last notification") { "com.instagram.android" in seen }
    }

    @Test fun `only chats are noted as seen, and nothing quiet, ongoing or empty`() {
        postAll(
            plain("com.whatsapp", 1) to ranking(),
            post("com.example.chat", 2) { setStyle(style(Triple("hi", 5, person("Ada")))) } to ranking(),
            plain("com.example.news", 3) to ranking(),
            post("com.whatsapp.w4b", 4) { setContentTitle("Backup").setOngoing(true) } to ranking(),
            post("com.facebook.orca", 5) { setContentTitle("3 chats").setGroup("g").setGroupSummary(true) } to ranking(),
            plain("com.facebook.mlite", 6, null, " ") to ranking(),
            plain(app.packageName, 7) to ranking(),
            plain("com.facebook.orca", 8).let { it to ranking(it.key, NotificationManager.IMPORTANCE_LOW) },
            plain(SMS_APP, 9) to ranking(),
        )
        assertEquals(setOf("com.whatsapp", "com.example.chat", "com.instagram.android"), seen)
    }

    @Test fun `texts are kept for the Display under their SMS thread`() {
        ShadowContentResolver.registerProviderInternal("mms-sms", Threads())
        val ada = person("Ada", "tel:%2B15550100")
        postAll(
            post(SMS_APP, 1) { setContentTitle("Ada").setStyle(style(Triple("one", 10, ada), Triple("mine", 20, null), Triple(" ", 25, ada))) } to ranking(),
            post(SMS_APP, 1) { setContentTitle("Ada").setStyle(style(Triple("mine", 20, null), Triple("two", 30, ada))) } to ranking(),
            post(SMS_APP, 2) { setStyle(style(Triple("all", 40, person("555 0101")), group = "Friends")).setShortcutId("friends") } to ranking(),
        )
        val chats = reach.theRecentChats().chats()
        assertEquals(listOf("friends", "77"), chats.map { it.id })
        assertEquals(listOf("Friends" to true, "Ada" to false), chats.map { it.title to it.group })
        assertEquals(listOf(listOf("5550101"), listOf("+15550100")), chats.map { it.numbers })
        assertEquals(listOf("two" to false, "mine" to true, "one" to false), chats[1].messages.map { it.text to it.outgoing })
        assertEquals(listOf("+15550100", "", "+15550100"), chats[1].messages.map { it.number })
    }

    @Test fun `the assistant reads the chats that are up`() {
        val ada = person("Ada")
        listOf(
            post("com.whatsapp", 1, time = 100) {
                setContentTitle("Ada").addAction(reply())
                setStyle(style(Triple("1", 1, ada), Triple("2", 2, ada), Triple("3", 3, null), Triple("4", 0, ada)))
            },
            post("com.example.chat", 2, time = 300) { setStyle(style(Triple("hi", 5, ada), group = "Friends")) },
            post(SMS_APP, 3, time = 200) { setContentTitle("Bo").setContentText("plain text") },
            plain("com.example.news", 4),
            post("com.whatsapp", 5) { setStyle(style(Triple("sum", 5, ada))).setGroup("g").setGroupSummary(true) },
        ).forEach { shadowOf(listener).addActiveNotification(it) }
        val chats = reach.theAssistant().messaging!!.chats()
        assertEquals(listOf("Friends", "Bo", "Ada"), chats.map { it.conversation.sender })
        assertEquals(listOf(true, false, false), chats.map { it.group })
        assertEquals(listOf(false, false, true), chats.map { it.canReply })
        assertEquals("com.example.chat", chats[0].conversation.app)
        assertEquals(listOf(Triple("Bo", "plain text", 200L)), chats[1].lines.map { Triple(it.sender, it.text, it.time) })
        // The last three lines, the wearer's own without a name, one without a time at its notification's.
        assertEquals(listOf(Triple("Ada", "2", 2L), Triple("", "3", 3L), Triple("Ada", "4", 100L)), chats[2].lines.map { Triple(it.sender, it.text, it.time) })
    }

    @Test fun `a chat is answered through its own reply, and not once it is gone`() {
        val note = post("com.whatsapp", 1) { setStyle(style(Triple("hi", 5, person("Ada")))).addAction(reply()) }
        shadowOf(listener).addActiveNotification(note)
        val messaging = reach.theAssistant().messaging!!
        val ada = messaging.chats().single().conversation
        assertEquals(null, messaging.reply(ada, "on my way"))
        val sent = shadowOf(app).broadcastIntents.last { it.action == "test.REPLY" }
        assertEquals("on my way", RemoteInput.getResultsFromIntent(sent).getCharSequence("answer").toString())
        assertEquals("that notification is gone", messaging.reply(ada.copy(key = "other"), "x"))
        assertEquals(null, messaging.lastAnnounced())
        listener.onListenerDisconnected()
        assertEquals(null, reach.theAssistant().messaging)
    }

    // ---- What is kept ----

    @Test fun `a reply is there while its notification is, and says whether the app took it`() = runBlocking {
        val replies = TextReplies()
        assertEquals("No reply in that conversation", replies.reply(app, "42", "x"))
        replies.put("42", "key", reply())
        assertTrue(replies.has("42"))
        assertNotNull(replies.byKey("key"))
        assertTrue("nothing sent, nothing to wait for", replies.taken("42", 1))
        assertEquals(null, replies.reply(app, "42", "x"))
        assertFalse(replies.taken("42", 1))
        assertEquals(null, replies.reply(app, "42", "x"))
        val taken = async(start = CoroutineStart.UNDISPATCHED) { replies.taken("42", 5_000) }
        replies.touched("key")
        assertTrue(taken.await())
        replies.remove("key")
        assertFalse(replies.has("42"))
        val bare = Notification.Action.Builder(null, "Open", PendingIntent.getBroadcast(app, 2, Intent("x"), PendingIntent.FLAG_IMMUTABLE)).build()
        assertEquals("The app gives no reply field", replies.send(app, bare, "x"))
    }

    @Test fun `recent chats keep the newest fifty messages of thirty chats`() {
        fun m(text: String, time: Long) = RecentChats.Message(text, "Ada", "", time, false)
        val recent = RecentChats()
        recent.remember("a", "Ada", false, listOf("+1 555 010 0100"), listOf(m("1", 1), m("3", 3)))
        recent.remember("a", "Ada B", false, listOf("+1 555 010 0100", "2"), listOf(m("3", 3), m("2", 2)))
        assertEquals(listOf("3", "2", "1"), recent.find("a")!!.messages.map { it.text })
        assertEquals("Ada B" to 2, recent.find("a")!!.run { title to numbers.size })
        assertEquals("a", recent.withNumber(listOf("5550100100"))?.id)
        assertEquals(null, recent.withNumber(listOf("5550100199")))
        recent.remember("a", "Ada", false, emptyList(), (10L..80L).map { m("$it", it) })
        assertEquals(50 to 80L, recent.find("a")!!.messages.run { size to first().time })
        (1..30).forEach { recent.remember("c$it", "C", false, emptyList(), listOf(m("x", 100L + it))) }
        assertEquals(null, recent.find("a"))
        assertEquals(30 to "c30", recent.chats().run { size to first().id })
        assertFalse(RecentChats.sameNumber("", ""))
    }

    @Test fun `muted apps and the seen ones are kept`() {
        val apps = reach.theNotifyApps()
        apps.set("a", false)
        apps.setAll(listOf("b", "c"), false)
        apps.set("b", true)
        apps.saw("x")
        val first = apps.seen.value.getValue("x")
        apps.saw("x")
        assertEquals(first, apps.seen.value.getValue("x"))
        val again = DefaultNotifyAppRepository(AppDisk.reopen())
        assertEquals(setOf("a", "c"), again.muted.value)
        assertEquals(mapOf("x" to first), again.seen.value)
    }

    /** The phone's "mms-sms" provider, as far as a recipient's thread id. */
    private class Threads : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor =
            MatrixCursor(arrayOf("_id")).apply { if (uri.getQueryParameters("recipient") == listOf("+15550100")) addRow(arrayOf(77L)) }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, v: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    }
}
