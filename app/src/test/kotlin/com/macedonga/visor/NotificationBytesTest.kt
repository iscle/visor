package com.macedonga.visor

import com.macedonga.visor.data.notifications.GlassesNotification
import com.macedonga.visor.data.notifications.GlassesNotification.Companion as N
import org.junit.Test

/** svc46 notifications against recorded.txt: each provider, and every optional there and not. */
class NotificationBytesTest {
    private val bare = GlassesNotification("key", "com.pkg", "App", "Title", "Text \u00e9", 1_700_000_000_123, 7, N.PROVIDER_MIRRORED, uuid = "11112222-3333-4444-8555-666677778888")
    private val full = bare.copy(
        type = N.TYPE_INCOMING_MESSAGE, sender = "Ann", senderId = "39333", threadId = "t1", isGroup = true, groupName = "Friends",
        actions = listOf("Reply", "Mute"), icon = byteArrayOf(1, 2, 3), importance = 5, flags = -1, category = "msg", channel = "c1",
    )

    private fun pinned(name: String, n: GlassesNotification) = pin("notification $name", still(n.envelope(), "1", ::isUuidText))

    @Test
    fun `an app's notification`() {
        pinned("app", bare)
        pinned("app, all empty", bare.copy(key = "", pkg = "", title = "", text = "", uuid = "", importance = -5, postTime = 0))
        pinned("app with icon and actions", bare.copy(icon = ByteArray(300) { 1 }, actions = listOf("Open")))
    }

    @Test
    fun `a mirrored one`() {
        pinned("mirrored bare", bare.copy(type = N.TYPE_MIRRORED))
        pinned("mirrored full", full.copy(type = N.TYPE_MIRRORED, provider = N.PROVIDER_MIRRORED))
    }

    @Test
    fun `messages of every provider`() {
        for (provider in listOf(N.PROVIDER_MESSENGER, N.PROVIDER_WHATSAPP, N.PROVIDER_INSTAGRAM, N.PROVIDER_NATIVE, N.PROVIDER_SMS)) {
            pinned("provider $provider full", full.copy(provider = provider))
            pinned("provider $provider bare", bare.copy(type = N.TYPE_INCOMING_MESSAGE, provider = provider))
            pinned("provider $provider group without a name", full.copy(provider = provider, groupName = ""))
            pinned("provider $provider one to one", full.copy(provider = provider, isGroup = false))
        }
    }

    @Test
    fun `a removal`() = pin("notification removal", N.removal("key", N.PROVIDER_SMS, "u1"))
}
