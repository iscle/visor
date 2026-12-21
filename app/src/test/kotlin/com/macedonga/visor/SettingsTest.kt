package com.macedonga.visor

import android.app.NotificationManager
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.net.Uri
import android.provider.MediaStore
import android.speech.RecognitionSupport
import android.speech.SpeechRecognizer
import androidx.core.net.toUri
import com.macedonga.visor.data.assistant.Fields
import com.macedonga.visor.data.assistant.PhoneDone
import com.macedonga.visor.data.assistant.api.ResponsesRequest
import com.macedonga.visor.data.preferences.DefaultPinRepository
import com.macedonga.visor.data.webapps.DefaultWebAppBluetoothRepository
import com.macedonga.visor.domain.model.apps.NetworkClient
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.AuthKind
import com.macedonga.visor.domain.model.settings.ConfigWrite
import com.macedonga.visor.domain.model.assistant.ChatGptSignIn
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.model.assistant.OAuthGrant
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.Transport
import com.macedonga.visor.domain.model.assistant.TtsPath
import com.macedonga.visor.domain.model.display.CaptionsChoice
import com.macedonga.visor.domain.model.display.CaptionsMode
import com.macedonga.visor.domain.model.display.PrompterLook
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.media.BroadcastCodec
import com.macedonga.visor.domain.model.media.LiveOverlay
import com.macedonga.visor.domain.model.media.LiveSettings
import com.macedonga.visor.domain.model.media.LiveWifi
import com.macedonga.visor.domain.model.media.StreamQuality
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.kit.protocol.Scope
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.AssociationInfoBuilder
import org.robolectric.shadows.ShadowSpeechRecognizer
import org.robolectric.util.ReflectionHelpers

/** Every setting that belongs to the phone: its default, what the setter does at once, and what a restart finds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsTest {
    private val web = FakeWeb().install()
    private lateinit var s: StoreReach

    @Before fun open() {
        FakeKeystore.install()
        s = graph()
    }

    @After fun close() {
        web.remove()
    }

    private fun restart() { s = restart(s) }

    // --- switches -----------------------------------------------------------

    @Test fun `notifications are on until switched off`() {
        assertTrue(s.notifyChoice().enabled.value)
        s.notifyChoice().set(false)
        assertFalse(s.notifyChoice().enabled.value)
        restart()
        assertFalse(s.notifyChoice().enabled.value)
        s.notifyChoice().set(true)
        restart()
        assertTrue(s.notifyChoice().enabled.value)
    }

    @Test fun `notifications only while locked`() {
        assertFalse(s.notifyChoice().onlyLocked.value)
        s.notifyChoice().setOnlyLocked(true)
        assertTrue(s.notifyChoice().onlyLocked.value)
        restart()
        assertTrue(s.notifyChoice().onlyLocked.value)
        assertTrue(s.notifyChoice().enabled.value)
    }

    @Test fun `keep on glasses, confirm and cards on the display are off until switched on, each by itself`() {
        fun now() = listOf(s.keep().on.value, s.confirm().on.value, s.cards().on.value)
        assertEquals(listOf(false, false, false), now())
        s.keep().set(true)
        assertEquals(listOf(true, false, false), now())
        restart()
        assertEquals(listOf(true, false, false), now())
        s.keep().set(false); s.confirm().set(true)
        assertEquals(listOf(false, true, false), now())
        restart()
        assertEquals(listOf(false, true, false), now())
        s.confirm().set(false); s.cards().set(true)
        assertEquals(listOf(false, false, true), now())
        restart()
        assertEquals(listOf(false, false, true), now())
    }

    @Test fun `steadying on the phone follows the glasses until chosen, and off is not unset`() {
        assertTrue(s.steady().on.value)
        // Gen 1 has no need of it.
        FakeGlasses(s, "Meta/hammerhead/hammerhead:14/UP1A/123456:user/release-keys").connect("S1")
        s.steady().on.await { !it }
        s.steady().set(true)
        s.steady().on.await { it }
        restart()
        FakeGlasses(s, "Meta/hammerhead/hammerhead:14/UP1A/123456:user/release-keys").connect("S1")
        s.steady().on.await { it }
        s.steady().set(false)
        s.steady().on.await { !it }
        restart()
        // Without glasses the default is on: only the kept "off" says otherwise.
        s.steady().on.await { !it }
    }

    @Test fun `the band is not shared until asked`() {
        assertFalse(s.band().shared.value)
        s.band().share(true)
        assertTrue(s.band().shared.value)
        restart()
        assertTrue(s.band().shared.value)
        s.band().share(false)
        assertFalse(s.band().shared.value)
        restart()
        assertFalse(s.band().shared.value)
    }

    // --- pins, imports, albums, apps -------------------------------------------

    @Test fun `pins start with the default ones, and none is not unset`() {
        val pins = { s.pins() }
        assertEquals(DefaultPinRepository.DEFAULT, pins().ids.value)
        pins().toggle("v:web")
        assertEquals(DefaultPinRepository.DEFAULT + "v:web", pins().ids.value)
        assertTrue(pins().has("v:web"))
        pins().toggle(DefaultPinRepository.DEFAULT[1])
        pins().move(0, 1)
        val want = listOf(DefaultPinRepository.DEFAULT[2], DefaultPinRepository.DEFAULT[0]) + DefaultPinRepository.DEFAULT.drop(3) + "v:web"
        assertEquals(want, pins().ids.value)
        restart()
        assertEquals(want, pins().ids.value)
        pins().set(emptyList())
        assertEquals(emptyList<String>(), pins().ids.value)
        restart()
        assertEquals(emptyList<String>(), pins().ids.value)
    }

    @Test fun `photos come over while charging until chosen otherwise`() {
        assertEquals(AutoImport.CHARGING, s.importChoice().mode.value)
        for (mode in listOf(AutoImport.OFF, AutoImport.ALWAYS, AutoImport.CHARGING)) {
            s.importChoice().set(mode)
            assertEquals(mode, s.importChoice().mode.value)
            restart()
            assertEquals(mode, s.importChoice().mode.value)
        }
    }

    @Test fun `albums keep their names and whether they are one`() {
        fun now() = Triple(s.albums().photos.value, s.albums().videos.value, s.albums().together.value)
        assertEquals(Triple("Visor", "Visor", false), now())
        assertEquals("Pictures/Visor" to "Movies/Visor", s.albums().path(false) to s.albums().path(true))
        s.albums().setPhotos("Trip")
        s.albums().setVideos(" .a/b ")
        assertEquals(Triple("Trip", "a b", false), now())
        restart()
        assertEquals(Triple("Trip", "a b", false), now())
        s.albums().setTogether(true)
        assertTrue(s.albums().together.value)
        restart()
        assertEquals(Triple("Trip", "a b", true), now())
        assertEquals("DCIM/Trip" to "DCIM/Trip", s.albums().path(false) to s.albums().path(true))
        // An empty name is the first one again.
        s.albums().setPhotos("")
        restart()
        assertEquals(Triple("Visor", "a b", true), now())
    }

    @Test fun `apps muted one by one, together and from a backup`() {
        assertEquals(emptySet<String>(), s.notifyApps().muted.value)
        s.notifyApps().set("a", false)
        s.notifyApps().setAll(listOf("b", "c"), false)
        assertEquals(setOf("a", "b", "c"), s.notifyApps().muted.value)
        restart()
        assertEquals(setOf("a", "b", "c"), s.notifyApps().muted.value)
        s.notifyApps().set("b", true)
        assertEquals(setOf("a", "c"), s.notifyApps().muted.value)
        restart()
        assertEquals(setOf("a", "c"), s.notifyApps().muted.value)
        s.notifyApps().restore(setOf("z"))
        assertEquals(setOf("z"), s.notifyApps().muted.value)
        restart()
        assertEquals(setOf("z"), s.notifyApps().muted.value)
        s.notifyApps().set("z", true)
        restart()
        assertEquals(emptySet<String>(), s.notifyApps().muted.value)
    }

    @Test fun `apps that posted are kept with when`() {
        assertEquals(emptyMap<String, Long>(), s.notifyApps().seen.value)
        val before = System.currentTimeMillis()
        s.notifyApps().saw("a")
        s.notifyApps().saw("b")
        val seen = s.notifyApps().seen.value
        assertEquals(setOf("a", "b"), seen.keys)
        assertTrue(seen.values.all { it in before..System.currentTimeMillis() })
        // Once a minute at most: the time stays.
        s.notifyApps().saw("a")
        assertEquals(seen, s.notifyApps().seen.value)
        restart()
        assertEquals(seen, s.notifyApps().seen.value)
        assertEquals(emptySet<String>(), s.notifyApps().muted.value)
    }

    // --- the Live view, captions, the teleprompter ------------------------------

    @Test fun `live settings`() {
        assertEquals(LiveSettings(), s.liveSettings().settings.value)
        val mine = LiveSettings(
            manual = true, quality = StreamQuality.LOW, bitrate = 1_234_567, frameRate = 24,
            overlays = setOf(LiveOverlay.GRID, LiveOverlay.READOUTS), replaySeconds = 30, listen = true,
            rtmpUrl = "rtmp://host/app", rtmpKey = "stream", rtmpCodec = BroadcastCodec.HEVC,
            wifi = LiveWifi.NETWORK, wifiSsid = "net", wifiPassword = "pass", wifiOpen = true,
        )
        s.liveSettings().update { mine }
        assertEquals(mine, s.liveSettings().settings.value)
        restart()
        assertEquals(mine, s.liveSettings().settings.value)
        // Every overlay off is not the default overlay.
        s.liveSettings().update { it.copy(overlays = emptySet(), wifi = LiveWifi.GLASSES) }
        restart()
        assertEquals(mine.copy(overlays = emptySet(), wifi = LiveWifi.GLASSES), s.liveSettings().settings.value)
        s.liveSettings().update { it.copy(wifi = LiveWifi.DIRECT) }
        restart()
        assertEquals(LiveWifi.DIRECT, s.liveSettings().settings.value.wifi)
    }

    @Test fun `captions or translation, and the languages`() {
        assertEquals(CaptionsChoice(CaptionsMode.CAPTIONS, "en", "es"), s.captionsChoices().choice.value)
        val mine = CaptionsChoice(CaptionsMode.TRANSLATION, "it", "de")
        s.captionsChoices().choose(mine)
        assertEquals(mine, s.captionsChoices().choice.value)
        restart()
        assertEquals(mine, s.captionsChoices().choice.value)
    }

    @Test fun `the teleprompter's script and look`() {
        assertEquals("", s.prompter().text.value)
        assertEquals(PrompterLook(35.0, 32.0, paged = false, followVoice = false), s.prompter().look.value)
        s.prompter().setText("one\ntwo")
        s.prompter().setLook(PrompterLook(28.5, 40.0, paged = true))
        assertEquals("one\ntwo", s.prompter().text.value)
        assertEquals(PrompterLook(28.5, 40.0, paged = true), s.prompter().look.value)
        restart()
        assertEquals("one\ntwo", s.prompter().text.value)
        assertEquals(PrompterLook(28.5, 40.0, paged = true), s.prompter().look.value)
    }

    @Test fun `the teleprompter follows the voice after a restart too`() {
        s.prompter().setLook(PrompterLook(followVoice = true))
        assertTrue(s.prompter().look.value.followVoice)
        restart()
        assertTrue(s.prompter().look.value.followVoice)
    }

    // --- the assistant ------------------------------------------------------------

    private fun config() = s.assistantConfig().config.value

    @Test fun `the assistant's settings`() {
        assertEquals(AssistantConfig(), config())
        val mine = AssistantConfig(
            enabled = false, provider = Provider.GEMINI, apiKey = "k", model = "m", linesModel = "l", baseUrl = "http://b/v1",
            webSearch = true, audioInput = true, vision = false, alwaysPhoto = true, voicePhotos = true, tts = TtsPath.CLOUD,
            ttsBaseUrl = "http://t/v1", ttsApiKey = "tk", ttsModel = "tm", ttsVoice = "tv", quietAfterActions = true,
            speechLanguage = "ru-RU", instructions = "be brief", memoryMinutes = 3, answerWaitSeconds = 20, chatGpt = "a@b.c",
            liveProvider = Provider.GROK, liveApiKey = "lk", liveBaseUrl = "http://l/v1", liveModel = "lm", liveVoice = "lv",
            phraseBaseUrl = "http://p/v1", phraseApiKey = "pk", phraseModel = "pm",
        )
        s.assistantConfig().update { mine }
        assertEquals(mine, config())
        restart()
        assertEquals(mine, config())
        s.assistantConfig().update { AssistantConfig() }
        restart()
        assertEquals(AssistantConfig(), config())
        s.assistantConfig().update { it.copy(tts = TtsPath.PHONE) }
        restart()
        assertEquals(TtsPath.PHONE, config().tts)
    }

    @Test fun `each provider keeps its own key and models`() {
        s.assistantConfig().update { it.copy(apiKey = "one", model = "m1", linesModel = "l1") }
        s.assistantConfig().switchProvider(Provider.GROQ)
        assertEquals(Triple("", "", ""), config().run { Triple(apiKey, model, linesModel) })
        s.assistantConfig().update { it.copy(apiKey = "two", model = "m2") }
        restart()
        assertEquals(Provider.GROQ to "two", config().provider to config().apiKey)
        s.assistantConfig().switchProvider(Provider.CLAUDE)
        assertEquals(Triple("one", "m1", "l1"), config().run { Triple(apiKey, model, linesModel) })
        restart()
        assertEquals(Triple("one", "m1", "l1"), config().run { Triple(apiKey, model, linesModel) })
        s.assistantConfig().switchProvider(Provider.GROQ)
        assertEquals("two" to "m2", config().apiKey to config().model)
    }

    @Test fun `the live provider keeps the key it shared when the main one moves on`() {
        s.assistantConfig().switchProvider(Provider.OPENAI)
        s.assistantConfig().update { it.copy(apiKey = "shared", liveProvider = Provider.OPENAI) }
        s.assistantConfig().switchProvider(Provider.CLAUDE)
        assertEquals("shared", config().liveApiKey)
        restart()
        assertEquals("shared", config().effectiveLiveKey)
    }

    @Test fun `each live provider keeps its key, model, voice and address`() {
        assertNull(config().liveProvider)
        s.assistantConfig().switchLiveProvider(Provider.OPENAI_COMPATIBLE)
        s.assistantConfig().update { it.copy(liveApiKey = "a", liveModel = "am", liveVoice = "av", liveBaseUrl = "http://mine/v1") }
        s.assistantConfig().switchLiveProvider(Provider.GROK)
        assertEquals(Triple("", "", ""), config().run { Triple(liveApiKey, liveModel, liveVoice) })
        s.assistantConfig().update { it.copy(liveApiKey = "g", liveBaseUrl = "http://other/v1") }
        restart()
        s.assistantConfig().switchLiveProvider(Provider.OPENAI_COMPATIBLE)
        assertEquals(listOf("a", "am", "av", "http://mine/v1"), config().run { listOf(liveApiKey, liveModel, liveVoice, liveBaseUrl) })
        s.assistantConfig().switchLiveProvider(null)
        assertNull(config().liveProvider)
        restart()
        assertNull(config().liveProvider)
        s.assistantConfig().switchLiveProvider(Provider.GROK)
        assertEquals("g", config().liveApiKey)
    }

    @Test fun `a live provider without a key of its own takes the one its provider had`() {
        s.assistantConfig().switchProvider(Provider.GEMINI)
        s.assistantConfig().update { it.copy(apiKey = "gem") }
        s.assistantConfig().switchProvider(Provider.CLAUDE)
        restart()
        s.assistantConfig().switchLiveProvider(Provider.GEMINI)
        assertEquals("gem", config().liveApiKey)
    }

    @Test fun `providers' slots go out and come back, unknown ones left out`() {
        s.assistantConfig().update { it.copy(apiKey = "now") }
        s.assistantConfig().importSlots(VisorJson.decodeFromString("""{"GROQ":{"key":"q","model":"qm","lines":"ql"},"NOBODY":{"key":"x"}}"""))
        s.assistantConfig().importLiveSlots(VisorJson.decodeFromString("""{"GROK":{"key":"g","model":"gm","voice":"gv","url":"u"},"CLAUDE":{"key":"x"}}"""))
        restart()
        val main = s.assistantConfig().exportSlots()
        assertEquals(setOf("CLAUDE", "GROQ"), main.keys)
        assertEquals("now", main.getValue("CLAUDE").key)
        assertEquals("ql", main.getValue("GROQ").lines)
        val live = s.assistantConfig().exportLiveSlots()
        assertEquals(setOf("GROK"), live.keys)
        assertEquals("gv", live.getValue("GROK").voice)
    }

    @Test fun `a model that cannot search or hear is tried again once that is turned on again`() {
        val store = { s.assistantConfig() }
        assertEquals(emptySet<String>() to emptySet<String>(), store().noSearch.value to store().noAudio.value)
        store().update { it.copy(model = "m", webSearch = true, audioInput = true) }
        store().markCannotSearch(config())
        store().markCannotHear(config().copy(model = "n"))
        assertEquals(setOf("CLAUDE m") to setOf("CLAUDE n"), store().noSearch.value to store().noAudio.value)
        restart()
        assertEquals(setOf("CLAUDE m") to setOf("CLAUDE n"), store().noSearch.value to store().noAudio.value)
        assertTrue(store().cannotSearch(config()))
        assertFalse(store().cannotHear(config()))
        // Off forgets nothing; on again does, and only its own.
        store().update { it.copy(webSearch = false) }
        assertTrue(store().cannotSearch(config()))
        store().update { it.copy(webSearch = true) }
        assertFalse(store().cannotSearch(config()))
        restart()
        assertEquals(emptySet<String>() to setOf("CLAUDE n"), store().noSearch.value to store().noAudio.value)
        store().update { it.copy(audioInput = false) }
        store().update { it.copy(audioInput = true) }
        restart()
        assertEquals(emptySet<String>(), store().noAudio.value)
    }

    @Test fun `what a server takes is kept until the model or the address changes`() {
        val store = { s.assistantConfig() }
        val a = Fields(reasoningOff = true, completionTokens = false, thinks = true)
        val b = Fields(reasoningOff = false, completionTokens = true)
        assertNull(store().fields("a"))
        store().keep("a", a); store().keep("b", b)
        assertEquals(a to b, store().fields("a") to store().fields("b"))
        restart()
        assertEquals(a to b, store().fields("a") to store().fields("b"))
        store().update { it.copy(apiKey = "k", instructions = "i") }
        assertEquals(a, store().fields("a"))
        val moves = listOf<(AssistantConfig) -> AssistantConfig>(
            { it.copy(provider = Provider.GROQ) }, { it.copy(baseUrl = "http://b/v1") }, { it.copy(model = "m") }, { it.copy(linesModel = "l") },
        )
        for (move in moves) {
            store().keep("a", a)
            store().update(move)
            assertNull(store().fields("a"))
            restart()
            assertNull(store().fields("a"))
        }
    }

    @Test fun `voices that need a session`() {
        val store = { s.assistantConfig() }
        assertEquals(emptySet<String>(), store().sessionVoices.value)
        store().markSessionVoice("a"); store().markSessionVoice("b")
        assertEquals(setOf("a", "b"), store().sessionVoices.value)
        restart()
        assertEquals(setOf("a", "b"), store().sessionVoices.value)
        store().forgetSessionVoice("a")
        restart()
        assertEquals(setOf("b"), store().sessionVoices.value)
    }

    @Test fun `a known service's address typed by hand is that service after a restart`() {
        s.assistantConfig().update {
            it.copy(provider = Provider.OPENAI_COMPATIBLE, baseUrl = Provider.GROQ.api + "/", liveProvider = Provider.OPENAI_COMPATIBLE, liveBaseUrl = Provider.GROK.api)
        }
        assertEquals(Provider.OPENAI_COMPATIBLE to Provider.OPENAI_COMPATIBLE, config().provider to config().liveProvider)
        restart()
        assertEquals(Provider.GROQ to Provider.GROK, config().provider to config().liveProvider)
    }

    @Test fun `a live provider that has no live models is none after a restart`() {
        s.assistantConfig().update { it.copy(liveProvider = Provider.CLAUDE) }
        assertEquals(Provider.CLAUDE, config().liveProvider)
        restart()
        assertNull(config().liveProvider)
    }

    // --- the ChatGPT plan ------------------------------------------------------------

    private val plan = JSONObject(
        """{"host_id":"urn:uuid:h","client_id":"app","access":"acc","refresh":"ref","expires_at":4102444800000,"id_token":"idt","email":"a@b.c","plan_note_shown":true}""",
    )

    /** As a backup holds it. */
    private fun planNow(): Map<String, Any>? = s.chatGpt().exportState()?.let { state ->
        JSONObject(VisorJson.encodeToString(state)).let { o -> o.keys().asSequence().associateWith { k -> o.get(k) } }
    }

    private fun importPlan(json: JSONObject) = s.chatGpt().importState(VisorJson.decodeFromString(json.toString()))

    @Test fun `the ChatGPT sign-in is kept`() {
        assertNull(s.chatGpt().exportState())
        assertFalse(s.chatGpt().noteShown.value)
        importPlan(plan)
        val want = plan.keys().asSequence().associateWith { plan.get(it) }
        assertEquals(want, planNow())
        assertEquals("a@b.c", config().chatGpt)
        restart()
        assertEquals(want, planNow())
        assertTrue(s.chatGpt().noteShown.value)
        assertEquals("a@b.c", config().chatGpt)
        // What a backup leaves empty stays.
        importPlan(JSONObject("""{"access":"","email":"","refresh":"new"}"""))
        restart()
        assertEquals(want + ("refresh" to "new"), planNow())
    }

    @Test fun `a ChatGPT sign-in in the browser is kept, and the next one is the same app on the same host`() {
        val first = signIn()
        assertEquals("dynamic_agent_client", first.getQueryParameter("client_id"))
        restart()
        val kept = planNow()!!
        assertEquals("app-9", kept["client_id"])
        assertEquals("at-9", kept["access"])
        assertEquals("rt-9", kept["refresh"])
        assertEquals("b@c.d", kept["email"])
        assertTrue((kept["id_token"] as String).startsWith("x."))
        assertTrue(kept["expires_at"] as Long > System.currentTimeMillis())
        assertEquals("b@c.d", config().chatGpt)
        val host = first.getQueryParameter("ext_agent_host_id")
        assertEquals(host, kept["host_id"])
        val second = signIn()
        assertEquals("app-9", second.getQueryParameter("client_id"))
        assertEquals(host, second.getQueryParameter("ext_agent_host_id"))
        assertEquals("b@c.d", second.getQueryParameter("login_hint"))
    }

    /** Signs in as the browser would, and returns the page it was sent to. */
    private fun signIn(): Uri {
        s.chatGpt().start()
        val page = Uri.parse((s.chatGpt().signIn.await { it is ChatGptSignIn.Waiting } as ChatGptSignIn.Waiting).url)
        val claims = JSONObject().put("nonce", page.getQueryParameter("nonce")).put("aud", "app-9")
            .put("iss", "https://auth.openai.com").put("email", "b@c.d")
        val id = "x." + Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().toByteArray()) + ".x"
        web.page("auth.openai.com/api/accounts/oauth/token") {
            FakeWeb.Page(
                JSONObject().put("access_token", "at-9").put("refresh_token", "rt-9").put("expires_in", 3600)
                    .put("scope", "chatgpt.tokens.use.direct").put("id_token", id).toString(),
            )
        }
        val back = page.getQueryParameter("redirect_uri") + "?code=c&client_id=app-9&state=" + page.getQueryParameter("state")
        // The browser's own request, on a socket: the fakes answer only the app's client.
        val at = back.toUri()
        Socket(at.host, at.port).use {
            it.getOutputStream().write("GET ${at.path}?${at.encodedQuery} HTTP/1.1\r\nHost: ${at.authority}\r\nConnection: close\r\n\r\n".toByteArray())
            it.getInputStream().readBytes()
        }
        assertEquals(ChatGptSignIn.Idle, s.chatGpt().signIn.await { it is ChatGptSignIn.Idle || it is ChatGptSignIn.Failed })
        return page
    }

    @Test fun `signing out of ChatGPT keeps the app's registration and forgets the session`() {
        importPlan(plan)
        s.chatGpt().signOut()
        val want = mapOf(
            "host_id" to "urn:uuid:h", "client_id" to "app", "access" to "", "refresh" to "", "expires_at" to 0L, "id_token" to "",
            "email" to "a@b.c", "plan_note_shown" to true,
        )
        assertEquals(want, planNow()?.mapValues { (_, v) -> if (v is Int) v.toLong() else v })
        assertEquals("", config().chatGpt)
        restart()
        assertEquals(want, planNow()?.mapValues { (_, v) -> if (v is Int) v.toLong() else v })
        assertEquals("", config().chatGpt)
    }

    @Test fun `the plan's note is shown once`() {
        s.chatGpt().noteSeen()
        assertTrue(s.chatGpt().noteShown.value)
        restart()
        assertTrue(s.chatGpt().noteShown.value)
    }

    @Test fun `a renewed ChatGPT session is the one kept`() {
        importPlan(JSONObject(plan.toString()).put("expires_at", 1L))
        web.page("oauth/token") { FakeWeb.Page("""{"access_token":"acc2","refresh_token":"ref2","expires_in":3600}""") }
        val before = System.currentTimeMillis()
        // The answer itself is offline; the session is renewed before it is asked for.
        runCatching { runBlocking { s.chatGpt().respond(ResponsesRequest("m", "", emptyList())) } }
        restart()
        val now = planNow()!!
        assertEquals("acc2" to "ref2", now["access"] to now["refresh"])
        assertTrue((now["expires_at"] as Long) in before + 3_600_000..System.currentTimeMillis() + 3_600_000)
        assertEquals("a@b.c", config().chatGpt)
    }

    @Test fun `a ChatGPT session that cannot be renewed ends, and its tokens go`() {
        importPlan(JSONObject(plan.toString()).put("expires_at", 1L))
        web.page("oauth/token") { FakeWeb.Page("""{"error":"invalid_grant"}""", 400) }
        assertTrue(runCatching { runBlocking { s.chatGpt().respond(ResponsesRequest("m", "", emptyList())) } }.isFailure)
        assertEquals("", config().chatGpt)
        restart()
        val now = planNow()!!
        assertEquals("" to "", now["access"] to now["refresh"])
        assertEquals("", config().chatGpt)
        assertEquals("", now["id_token"])
    }

    // --- servers, keys, accounts ----------------------------------------------------

    @Test fun `MCP servers with all they hold`() {
        assertEquals(emptyList<McpServer>(), s.mcp().servers.value)
        val grant = OAuthGrant(
            "iss", "http://a", "http://t", "http://r", "ci", "cs", "client_secret_post", "red", "sc", "res", manualClient = true,
            accessToken = "at", refreshToken = "rt", expiresAt = 4102444800000, lifeMs = 3_600_000,
        )
        val a = McpServer(
            "a", "A", "http://a/mcp", enabled = false, auth = AuthKind.OAUTH, secret = "s", header = "h", off = setOf("t1", "t2"),
            transport = Transport.SSE, clientId = "c", clientSecret = "d", redirect = "e", oauth = grant,
        )
        val b = McpServer("b", "B", "http://b/mcp")
        s.mcp().add(a); s.mcp().add(b)
        assertEquals(listOf(a, b), s.mcp().servers.value)
        restart()
        assertEquals(listOf(a, b), s.mcp().servers.value)
        s.mcp().update("b") { it.copy(auth = AuthKind.TOKEN, secret = "x") }
        s.mcp().update("gone") { it.copy(name = "never") }
        assertEquals("x", s.mcp().get("b")?.secret)
        s.mcp().remove("a")
        restart()
        assertEquals(listOf(b.copy(auth = AuthKind.TOKEN, secret = "x")), s.mcp().servers.value)
    }

    @Test fun `Spotify's app`() {
        assertEquals("" to "", s.spotify().clientId to s.spotify().clientSecret)
        assertFalse(s.spotify().ready)
        s.spotify().clientId = " id "
        assertFalse(s.spotify().ready)
        s.spotify().clientSecret = "secret\n"
        assertEquals("id" to "secret", s.spotify().clientId to s.spotify().clientSecret)
        restart()
        assertEquals("id" to "secret", s.spotify().clientId to s.spotify().clientSecret)
        assertTrue(s.spotify().ready)
    }

    @Test fun `the Meta login's device id is made once`() {
        val made = s.metaLogin().deviceId
        assertTrue(made.isNotBlank())
        assertEquals(made, s.metaLogin().deviceId)
        restart()
        assertEquals(made, s.metaLogin().deviceId)
        s.metaLogin().restoreLogin("FRL.one", " ")
        assertEquals(made, s.metaLogin().deviceId)
        s.metaLogin().restoreLogin("FRL.two", "from-a-backup")
        assertEquals("from-a-backup", s.metaLogin().deviceId)
        restart()
        assertEquals("from-a-backup", s.metaLogin().deviceId)
        assertEquals("FRL.two" to "from-a-backup", s.metaLogin().exportLogin())
    }

    // --- developer mode and the VDK -------------------------------------------------

    @Test fun `developer mode and whether its token is asked for`() {
        assertFalse(s.developer().on.value)
        assertFalse(s.developer().tokenRequired.value)
        s.developer().set(true)
        assertTrue(s.developer().on.value)
        restart()
        assertTrue(s.developer().on.value)
        assertFalse(s.developer().tokenRequired.value)
        s.developer().requireToken(true)
        assertTrue(s.developer().tokenRequired.value)
        s.developer().set(false)
        restart()
        assertFalse(s.developer().on.value)
        assertTrue(s.developer().tokenRequired.value)
    }

    @Test fun `developer mode's token is made once and stays until renewed`() {
        val made = s.developer().token.value
        assertTrue(made.isNotBlank())
        assertTrue(s.developer().holds(made))
        assertFalse(s.developer().holds(null))
        restart()
        assertEquals(made, s.developer().token.value)
        s.developer().renewToken()
        val renewed = s.developer().token.value
        assertNotEquals(made, renewed)
        assertFalse(s.developer().holds(made))
        restart()
        assertEquals(renewed, s.developer().token.value)
        s.developer().restoreToken(" ")
        assertEquals(renewed, s.developer().token.value)
        s.developer().restoreToken("from-a-backup")
        assertEquals("from-a-backup", s.developer().token.value)
        restart()
        assertTrue(s.developer().holds("from-a-backup"))
    }

    @Test fun `the VDK's network door, on this phone only until opened`() {
        assertFalse(s.kitClients().on.value)
        assertFalse(s.kitClients().lan.value)
        s.kitClients().setOn(true)
        assertTrue(s.kitClients().on.value)
        restart()
        assertTrue(s.kitClients().on.value)
        assertFalse(s.kitClients().lan.value)
        s.kitClients().setOn(false)
        s.kitClients().setLan(true)
        assertTrue(s.kitClients().lan.value)
        restart()
        assertFalse(s.kitClients().on.value)
        assertTrue(s.kitClients().lan.value)
    }

    @Test fun `the VDK's network clients are known by their token`() {
        val store = { s.kitClients() }
        assertEquals(emptyList<NetworkClient>(), store().all.value)
        val scopes = setOf(Scope.STATE, Scope.CAMERA)
        val a = store().add("a", scopes, "http://hook", listOf("one", "two"))
        val b = store().add("b", setOf(Scope.BAND), " ", listOf("dropped"))
        restart()
        assertEquals(listOf("a", "b"), store().all.value.map { it.name })
        assertEquals("a", store().byToken(a)?.name)
        assertEquals("http://hook" to listOf("one", "two"), store().byToken(a)?.run { webhook to topics })
        assertEquals(null to emptyList<String>(), store().byToken(b)?.run { webhook to topics })
        assertEquals(scopes, store().scopesOf("a"))
        assertNull(store().byToken("other"))
        // The same name again: the old token is worth nothing.
        val again = store().add("a", setOf(Scope.STATE), null, emptyList())
        store().remove("b")
        restart()
        assertNull(store().byToken(a)); assertNull(store().byToken(b))
        assertEquals(setOf(Scope.STATE), store().byToken(again)?.scopes)
        val restored = NetworkClient("c", setOf(Scope.VOICE), "hash", "http://c", listOf("t"))
        store().restore(on = false, lan = false, clients = listOf(restored))
        restart()
        assertEquals(setOf("a", "c"), store().all.value.map { it.name }.toSet())
        assertEquals(restored, store().all.value.first { it.name == "c" })
    }

    private fun install(pkg: String, certificate: String, vararg handlers: Pair<String, String>) {
        val signing = Shadow.newInstanceOf(SigningInfo::class.java).also { shadowOf(it).setSignatures(arrayOf(Signature(certificate.toByteArray()))) }
        val pm = shadowOf(visor.packageManager)
        pm.installPackage(PackageInfo().apply {
            packageName = pkg
            signingInfo = signing
            applicationInfo = ApplicationInfo().apply { packageName = pkg; name = pkg; nonLocalizedLabel = pkg.substringAfterLast('.') }
        })
        for ((action, category) in handlers) {
            val activity = ComponentName(pkg, "$pkg.$category")
            pm.addActivityIfNotPresent(activity)
            pm.addIntentFilterForActivity(activity, IntentFilter(action).apply { addCategory(category); addCategory(Intent.CATEGORY_DEFAULT) })
        }
    }

    @Test fun `what apps may do through the VDK, while they are the ones that were asked about`() {
        val store = { s.kitGrants() }
        assertEquals(emptySet<String>(), store().all.value.keys)
        assertFalse(store().set("not.there", setOf(Scope.STATE)))
        install("app.one", "aa")
        install("app.two", "bb")
        assertTrue(store().set("app.one", setOf(Scope.STATE, Scope.CAMERA)))
        assertTrue(store().set("app.two", setOf(Scope.BAND)))
        assertEquals(setOf(Scope.STATE, Scope.CAMERA), store().scopesOf("app.one"))
        store().allowOnce("app.one", setOf(Scope.VOICE))
        assertEquals(setOf(Scope.STATE, Scope.CAMERA, Scope.VOICE), store().scopesOf("app.one"))
        restart()
        assertEquals(setOf("app.one", "app.two"), store().all.value.keys)
        assertEquals(setOf(Scope.STATE, Scope.CAMERA), store().scopesOf("app.one"))
        // Another app under the same name is not the one that was allowed.
        install("app.one", "cc")
        assertEquals(emptySet<Scope>(), store().scopesOf("app.one"))
        assertEquals(setOf(Scope.BAND), store().scopesOf("app.two"))
        store().set("app.two", emptySet())
        restart()
        assertEquals(emptySet<Scope>(), store().scopesOf("app.two"))
    }

    @Test fun `what web apps may do through the VDK`() {
        val store = { s.kitWebApps() }
        assertEquals(emptyMap<String, Set<Scope>>(), store().grants.value)
        store().setScopes("https://a.test", setOf(Scope.STATE, Scope.MOTION))
        store().setScopes("https://b.test", setOf(Scope.BAND))
        assertEquals(setOf(Scope.STATE, Scope.MOTION), store().scopesOf("https://a.test"))
        restart()
        assertEquals(mapOf("https://a.test" to setOf(Scope.STATE, Scope.MOTION), "https://b.test" to setOf(Scope.BAND)), store().grants.value)
        store().setScopes("https://a.test", emptySet())
        assertEquals(setOf("https://b.test"), store().grants.value.keys)
        restart()
        assertEquals(setOf("https://b.test"), store().grants.value.keys)
        assertEquals(emptySet<Scope>(), store().scopesOf("https://a.test"))
    }

    @Test fun `web apps that may scan, once the glasses took it`() = runBlocking {
        assertEquals(emptySet<String>(), s.webApps().allowed.value)
        FakeGlasses(s).apply { params[DefaultWebAppBluetoothRepository.PARAM] = "[]" }.connect("S1")
        assertEquals(ConfigWrite.Sent, s.webApps().allow("https://a.test/page", true))
        assertEquals(ConfigWrite.Sent, s.webApps().allow("https://b.test", true))
        assertEquals(setOf("https://a.test", "https://b.test"), s.webApps().allowed.value)
        restart()
        assertEquals(setOf("https://a.test", "https://b.test"), s.webApps().allowed.value)
        assertTrue(s.webApps().isAllowed("https://a.test/other"))
        FakeGlasses(s).apply { params[DefaultWebAppBluetoothRepository.PARAM] = "[]" }.connect("S1")
        assertEquals(ConfigWrite.Sent, s.webApps().allow("https://a.test", false))
        restart()
        assertEquals(setOf("https://b.test"), s.webApps().allowed.value)
        // Refused by the glasses, it is not kept here either.
        FakeGlasses(s).apply { params["other.param"] = true }.connect("S2")
        assertEquals(ConfigWrite.Failed("these glasses' software does not let web apps scan"), s.webApps().allow("https://c.test", true))
        assertEquals(setOf("https://b.test"), s.webApps().allowed.value)
    }

    // --- the phone's side of the glasses -----------------------------------------------

    /** What the Display is told on svc87 for [type], read off a real link. */
    private fun maps(type: Int, values: ByteArray = ByteArray(0)): Wire.Fields = runBlocking {
        withTimeout(30_000) {
            val loop = Loop.open()
            s.maps().respond(message(5, type, values), loop.phone)
            Wire.parse(loop.glasses.receive().payload)
        }
    }

    private fun mapsNow() = maps(0).let { v -> Triple(v.varint(1), v.varint(3), Wire.parse(v.bytes(7)).varint(1)) }

    @Test fun `the Display's maps settings`() {
        // Not muted (2), in perspective (1), nav2 off as in Meta's app.
        assertEquals(Triple(2L, 1L, 0L), mapsNow())
        fun set(values: ByteArray) = maps(1, Wire.message { bytes(1, values) })
        assertEquals(1L, set(Wire.message { varint(1, 1) }).varint(1))
        set(Wire.message { varint(3, 2) })
        set(Wire.message { bytes(7, Wire.message { varint(1, 1) }) })
        assertEquals(Triple(1L, 2L, 1L), mapsNow())
        restart()
        assertEquals(Triple(1L, 2L, 1L), mapsNow())
        // Values it does not have change nothing.
        set(Wire.message { varint(1, 9); varint(3, 9) })
        assertEquals(Triple(1L, 2L, 1L), mapsNow())
        set(Wire.message { varint(1, 2); varint(3, 1); bytes(7, Wire.message { varint(1, 0) }) })
        restart()
        assertEquals(Triple(2L, 1L, 0L), mapsNow())
    }

    @Test fun `with several players, the one that played last`() = runBlocking {
        val play = MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH to Intent.CATEGORY_DEFAULT
        val launch = Intent.ACTION_MAIN to Intent.CATEGORY_LAUNCHER
        install("play.alpha", "aa", play, launch)
        install("play.beta", "bb", play, launch)
        assertTrue(s.phone().play("", "") is PhoneDone.Failed)
        assertEquals("beta", s.phone().play("", "beta").app)
        assertEquals("beta", s.phone().play("", "").app)
        restart()
        assertEquals("beta", s.phone().play("", "").app)
    }

    @Test fun `each pair is asked about as a companion once`() {
        shadowOf(visor.packageManager).setSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP, true)
        val cdm = visor.getSystemService(CompanionDeviceManager::class.java)
        fun asked(address: String) = s.companions().firstAsk(address)
        assertTrue(asked("aa:bb:cc:00:00:01"))
        assertFalse(asked("AA:BB:CC:00:00:01"))
        restart()
        assertFalse(asked("aa:bb:cc:00:00:01"))
        assertTrue(asked("AA:BB:CC:00:00:02"))
    }

    @Test fun `each companion is observed once, and again after it was gone`() {
        val cdm = visor.getSystemService(CompanionDeviceManager::class.java)
        fun add(id: Int) = shadowOf(cdm).addAssociation(
            AssociationInfoBuilder.newBuilder().setId(id).setUserId(0).setPackageName(visor.packageName).setDeviceMacAddress("AA:BB:CC:00:00:0$id")
                .setDisplayName("g$id").build(),
        )
        /** The last association Android is asked to observe, after the test itself asked for [marker]. */
        fun askedAfter(marker: Int): Int {
            cdm.startObservingDevicePresence(ObservingDevicePresenceRequest.Builder().setAssociationId(marker).build())
            s.companions().observe()
            return shadowOf(cdm).lastObservingDevicePresenceRequestAssociationId
        }
        add(1)
        s.companions().observe()
        assertEquals(1, shadowOf(cdm).lastObservingDevicePresenceRequestAssociationId)
        add(2)
        assertEquals(2, askedAfter(1))
        assertEquals(listOf(1, 2), listOf(askedAfter(1), askedAfter(2)))
        restart()
        assertEquals(listOf(1, 2), listOf(askedAfter(1), askedAfter(2)))
        cdm.disassociate(1)
        assertEquals(2, askedAfter(2))
        add(1)
        restart()
        assertEquals(1, askedAfter(2))
    }

    private var answered: SpeechRecognizer? = null

    /** Listens from now on for the language whose speech model the assistant asks the phone for. */
    private fun speechModelLater(): () -> String {
        val notes = CopyOnWriteArrayList<String>()
        val job = CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) { s.answering().notes.collect(notes::add) }
        return {
            val none = RecognitionSupport.Builder().build()
            until("a speech model") {
                // Each recogniser is answered once.
                val asking = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
                if (asking != null && asking !== answered && runCatching { shadowOf(asking).triggerSupportResult(none) }.isSuccess) answered = asking
                notes.any { DOWNLOADING in it }
            }
            job.cancel()
            notes.first { DOWNLOADING in it }.substringAfter(DOWNLOADING)
        }
    }

    @Test fun `the glasses' last language is the one to hear before they connect`() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        assertEquals("en-US", speechModelLater()())
        val glasses = FakeGlasses(s).apply { locale = "it_IT" }
        // Asked for on hearing it, once it is kept.
        val model = speechModelLater()
        glasses.connect("S1")
        assertEquals("it-IT", model())
        restart()
        assertEquals("it-IT", speechModelLater()())
    }

    // --- the app itself ------------------------------------------------------------

    @Test fun `the first run is over once done`() {
        assertTrue(s.firstRun().pending)
        restart()
        assertTrue(s.firstRun().pending)
        s.firstRun().done()
        assertFalse(s.firstRun().pending)
        restart()
        assertFalse(s.firstRun().pending)
    }

    @Test fun `with a pair set up there is no first run`() {
        runBlocking { s.identities().save(FakeGlasses.bundle("S1")) }
        assertFalse(s.firstRun().pending)
    }

    @Test fun `updates are looked for until switched off`() {
        assertTrue(s.updates().enabled.value)
        assertNull(s.updates().newer.value)
        s.updates().setEnabled(false)
        assertFalse(s.updates().enabled.value)
        restart()
        assertFalse(s.updates().enabled.value)
        s.updates().setEnabled(true)
        restart()
        assertTrue(s.updates().enabled.value)
    }

    @Test fun `a newer release is remembered, and told about once`() {
        // Only a tagged build looks: VISOR_VERSION_NAME=998.0.0 ./gradlew :app:testDebugUnitTest
        assumeTrue(BuildConfig.TAGGED)
        web.page("releases/latest") { FakeWeb.Page("""{"tag_name":"v999.0.0","html_url":"https://x.test/r"}""") }
        // The look the app takes as it starts would come in between.
        runBlocking { ReflectionHelpers.getField<Job?>(s.updates(), "loop")?.cancelAndJoin() }
        s.updates().setEnabled(true)
        looked()
        assertEquals("999.0.0", s.updates().newer.value?.version)
        val told = visor.getSystemService(NotificationManager::class.java)
        assertEquals(1, shadowOf(told).size())
        restart()
        assertEquals("999.0.0" to "https://x.test/r", s.updates().newer.value?.run { version to url })
        told.cancelAll()
        s.updates().setEnabled(false)
        assertNull(s.updates().newer.value)
        // Found again, and the same one is not told twice.
        s.updates().setEnabled(true)
        looked()
        assertEquals("999.0.0", s.updates().newer.value?.version)
        assertEquals(0, shadowOf(told).size())
    }

    /** Waits for the whole look to end: that a release was told about is stored last, after it shows. */
    private fun looked() {
        val looks = ReflectionHelpers.getField<CoroutineScope>(s.updates(), "scope").coroutineContext.job
        runBlocking { withTimeout(30_000) { looks.children.toList().joinAll() } }
    }

    @Test fun `when the last backup was saved`() = runBlocking {
        assertNull(s.backups().last.value)
        val uri = Uri.parse("content://backups/one")
        shadowOf(visor.contentResolver).registerOutputStream(uri, ByteArrayOutputStream())
        val before = System.currentTimeMillis()
        s.backups().save(uri.toString())
        val at = s.backups().last.value!!
        assertTrue(at in before..System.currentTimeMillis())
        restart()
        assertEquals(at, s.backups().last.value)
        shadowOf(visor.contentResolver).registerOutputStream(uri, ByteArrayOutputStream())
        s.backups().saveEncrypted(uri.toString(), "passphrase".toCharArray())
        val sealed = s.backups().last.value!!
        assertTrue(sealed >= at)
        restart()
        assertEquals(sealed, s.backups().last.value)
    }

    private companion object {
        const val DOWNLOADING = "downloading the phone's speech model for "
    }
}
