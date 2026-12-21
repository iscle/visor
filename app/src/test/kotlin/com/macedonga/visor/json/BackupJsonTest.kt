package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.FakeKeystore
import com.macedonga.visor.JsonReach
import com.macedonga.visor.data.band.BandRecord
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.pemToPrivateKey
import com.macedonga.visor.domain.model.apps.NetworkClient
import com.macedonga.visor.domain.model.assistant.AuthKind
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.model.assistant.OAuthGrant
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.Transport
import com.macedonga.visor.domain.model.assistant.TtsPath
import com.macedonga.visor.domain.model.backup.BackupFile
import com.macedonga.visor.domain.model.backup.InvalidBackupException
import com.macedonga.visor.domain.model.backup.RestoreState
import com.macedonga.visor.domain.model.backup.RestoredBackup
import com.macedonga.visor.domain.model.backup.WrongPassphraseException
import com.macedonga.visor.domain.model.media.AutoImport
import com.macedonga.visor.domain.model.media.LiveOverlay
import com.macedonga.visor.domain.model.media.LiveWifi
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.kit.protocol.Scope
import java.io.File
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The backup file, plain and with keys: what is in it with everything set, and what comes back from it, old ones and odd ones too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupJsonTest {
    @Before fun keys() {
        FakeKeystore.install()
        FakeHttp.start { throw IOException("no network in tests: $it") }
    }

    private val r: JsonReach by lazy { reach() }
    private val pem = javaClass.classLoader!!.getResource("backup-v3.6.1.key.txt")!!.readBytes()
    private val pkcs8 = Base64.getEncoder().encodeToString(pem.pemToPrivateKey().encoded)

    /** Everything a backup holds, set through the stores. */
    private fun fill() {
        r.assistantConfigStore().update {
            it.copy(
                enabled = false, provider = Provider.GROQ, apiKey = "gsk/test", model = "openai/gpt", linesModel = "lines", baseUrl = "http://lm.test/v1", webSearch = true, audioInput = true, vision = false,
                alwaysPhoto = true, voicePhotos = true, tts = TtsPath.CLOUD, ttsBaseUrl = "http://tts.test/v1", ttsApiKey = "sk-tts", ttsModel = "tts-1", ttsVoice = "mia", quietAfterActions = true,
                speechLanguage = "it-IT", instructions = "Say \"ciao\" / è 🗼\nthen stop", memoryMinutes = 25, answerWaitSeconds = 55, chatGpt = "a@b.test", liveProvider = Provider.OPENAI_COMPATIBLE,
                liveApiKey = "sk-live", liveBaseUrl = "http://live.test/v1", liveModel = "omni", liveVoice = "eve", phraseBaseUrl = "http://phrase.test", phraseApiKey = "sk-phrase", phraseModel = "p",
            )
        }
        r.assistantConfigStore().switchProvider(Provider.CLAUDE)
        r.assistantConfigStore().update { it.copy(apiKey = "sk-ant") }
        r.notifyChoice().set(false)
        r.notifyChoice().setOnlyLocked(true)
        r.notifyApps().restore(setOf("b.app", "a.app"))
        r.importChoice().set(AutoImport.entries.last())
        r.albums().setPhotos("My photos")
        r.albums().setVideos("Vid/eos")
        r.albums().setTogether(true)
        r.liveSettingsStore().update {
            it.copy(
                manual = true, bitrate = 8_000_000, frameRate = 24, overlays = setOf(LiveOverlay.GRID, LiveOverlay.READOUTS), replaySeconds = 60, listen = true, rtmpUrl = "rtmp://x.test/live", rtmpKey = "key/1",
                wifi = LiveWifi.NETWORK, wifiSsid = "Casa", wifiPassword = "wifi-test", wifiOpen = true,
            )
        }
        r.pins().set(listOf("g:a", "v:b"))
        r.mcpStore().add(
            McpServer(
                "srv-1", "Home", "http://127.0.0.1:9/mcp", enabled = false, auth = AuthKind.OAUTH, secret = "s", header = "X-Key", off = setOf("a", "z"), transport = Transport.SSE, clientId = "c", clientSecret = "cs", redirect = "r",
                oauth = OAuthGrant("i", "a", "t", "r", "c", "cs", "client_secret_post", "r", "s", "res", true, "at", "rt", 4_102_444_800_000, 3_600_000),
            ),
        )
        r.mcpStore().add(McpServer("srv-2", "Plain", "http://127.0.0.1:9/plain", enabled = false))
        runBlocking { r.identityStore().save(IdentityBundle(pem, "AA:BB:CC:DD:EE:01", "SERIAL1", "2026-01-01T00:00:00Z", "change-owner", "owned", ByteArray(64) { it.toByte() })) }
        runBlocking { r.identityStore().save(IdentityBundle(pem, "AA:BB:CC:DD:EE:02", "SERIAL2", "2026-02-01T00:00:00Z", "band", "owned")) }
        runBlocking { r.identityStore().choose("SERIAL1") }
        r.metaLogin().restoreLogin("FRLA/test", "11111111-2222-4333-8444-555555555555")
        r.bands().save(BandRecord("BAND1", "AA:BB:CC:DD:EE:03", byteArrayOf(-1, -2, -3), "SERIAL1", byteArrayOf(1, 2, 3)))
        r.bands().save(BandRecord("BAND2", "AA:BB:CC:DD:EE:04", null, null))
        Seams.importToolkit(
            r.toolkitStore(),
            """{"app_key":"$pkcs8","app_pub":"00ff","allowed":true,"pairs":{"SERIAL1":{"authority":"$pkcs8","authority_pub":"01","version":4102444800000,"salt":"02","group":"03","devices":"aa,bb","granted":true,"format":5,"manifest":"AQI="}}}""",
        )
        Seams.importPlan(r.chatGptPlan(), """{"host_id":"urn:uuid:h","client_id":"client-test","access":"at-test","refresh":"rt-test","expires_at":4102444800000,"id_token":"a.b.c","email":"a@b.test","plan_note_shown":true}""")
        r.spotifySearch().clientId = "spot-id"
        r.spotifySearch().clientSecret = "spot-secret"
        r.developerMode().restoreToken("dev-token")
        r.developerMode().requireToken(true)
        r.developerMode().set(true)
        r.networkClients().restore(true, true, listOf(
            NetworkClient("laptop", linkedSetOf(Scope("media.read"), Scope("camera")), "ab12", "https://hook.test/x", listOf("link", "media")),
            NetworkClient("bare", emptySet(), "cd34"),
        ))
        glasses(mapOf("sg_do_not_disturb" to "true", "wakeword_enabled" to "false", "assistant_voice_id" to "it_IT/\"x\"", "battery_saver_mode_enabled" to "false", "nobody_knows_this" to "1"))
    }

    /** As if the glasses' settings had been read: no way in without a link. */
    @Suppress("UNCHECKED_CAST")
    private fun glasses(stored: Map<String, String>) {
        (Private.get(r.glassesSettings(), "_state") as MutableStateFlow<SettingsState>).value = SettingsState(stored = stored, readAt = 1_800_000_000_000, pair = "SERIAL1")
    }

    private fun steady(json: JsonElement): JsonElement = Golden.hide(json, "saved", Golden.INSTANT)

    private fun restore(json: String, encrypted: Boolean): Result<RestoredBackup> {
        Seams.restore(r.backups(), json, encrypted)
        return await("the end of the restore") {
            when (val s = r.backups().restore.value) {
                is RestoreState.Done -> Result.success(s.backup)
                is RestoreState.Failed -> Result.failure(s.cause)
                RestoreState.Idle, is RestoreState.Running -> null
            }
        }
    }

    @Test fun `everything, plain and with keys`() {
        fill()
        // Key order too: a plain backup is a file people open.
        Golden.check("backup/plain", Seams.backup(r.backups(), false), ordered = true, normalise = ::steady)
        Golden.check("backup/full", Seams.backup(r.backups(), true), ordered = true, normalise = ::steady)
    }

    @Test fun `an app with nothing set`() {
        Golden.check("backup/empty-plain", Seams.backup(r.backups(), false), normalise = ::steady)
        Golden.check("backup/empty-full", Seams.backup(r.backups(), true)) { Golden.hide(steady(it), "token", Regex("[A-Za-z0-9_-]{22}")) }
    }

    @Test fun `a full backup on a new phone gives the same backup again`() {
        val want = Golden.text("backup/full")
        val end = restore(want, true).getOrThrow()
        assertEquals(RestoredBackup(notWritten = (Golden.parse(want) as JsonObject)["glasses"]!!.let { (it as JsonObject).size }, voiceChecked = true, credentialsRestored = true, identitiesRestored = 2), end)
        // The glasses' part is only known once they are read.
        Golden.check("backup/full-restored", Seams.backup(r.backups(), true), normalise = ::steady)
        // And after the process died.
        r.diary()
        Golden.check("backup/full-restored", Seams.backup(restarted().backups(), true), normalise = ::steady)
    }

    @Test fun `a plain backup brings no keys, and leaves those here alone`() {
        r.assistantConfigStore().update { it.copy(apiKey = "mine", ttsApiKey = "mine too") }
        val want = Golden.text("backup/plain")
        assertEquals(RestoredBackup(notWritten = (Golden.parse(want) as JsonObject)["glasses"]!!.let { (it as JsonObject).size }, voiceChecked = true), restore(want, false).getOrThrow())
        Golden.check("backup/plain-restored", Seams.backup(r.backups(), true)) {
            Golden.hide(Golden.hide(steady(it), "token", Regex("[A-Za-z0-9_-]{22}")), "id", Regex(".*"))
        }
        // Keys in a plain file are not taken either.
        restore("""{"visor":1,"assistant":{"apiKey":"theirs","slots":{"GROQ":{"key":"theirs"}}},"credentials":{"currentSerial":"X","spotify":{"clientId":"theirs"}}}""", false).getOrThrow()
        assertEquals("mine", r.assistantConfigStore().config.value.apiKey)
        assertEquals("", r.spotifySearch().clientId)
    }

    @Test fun `saved to a file and read back, plain and encrypted`() = runBlocking {
        fill()
        val f = File.createTempFile("visor", ".json")
        r.backups().save("file://${f.path}")
        Golden.check("backup/plain", f.readText(), normalise = ::steady)
        assertTrue("people read it", f.readText().startsWith("{\n  \"visor\": 1,\n"))
        val (plain, json) = Seams.open(r.backups(), "file://${f.path}")!!
        assertTrue(plain is BackupFile.Plain)
        Golden.check("backup/plain", json, normalise = ::steady)

        r.backups().saveEncrypted("file://${f.path}", "a passphrase".toCharArray())
        val b64 = Regex("[A-Za-z0-9+/]+=*")
        Golden.check("backup/envelope", f.readText(), ordered = true) { listOf("salt", "iv", "ciphertext").fold(steady(it)) { j, k -> Golden.hide(j, k, b64) } }
        val (file, envelope) = Seams.open(r.backups(), "file://${f.path}")!!
        assertTrue(System.currentTimeMillis() - (file as BackupFile.Encrypted).savedAt!! in 0..600_000)
        Golden.check("backup/full", Seams.decrypt(r.backups(), envelope, "a passphrase"), normalise = ::steady)
        assertTrue(runCatching { Seams.decrypt(r.backups(), envelope, "another one") }.exceptionOrNull() is WrongPassphraseException)
    }

    @Test fun `files that are no backup, and broken envelopes`() = runBlocking {
        val f = File.createTempFile("visor", ".json")
        suspend fun open(text: String) = f.writeText(text).let { runCatching { Seams.open(r.backups(), "file://${f.path}") } }
        assertNull(open("{}").getOrThrow())
        assertNull(open("""{"encrypted":true}""").getOrThrow())
        for (bad in listOf("", "[]", "text", "{\"visor\":1")) assertTrue(bad, open(bad).isFailure)
        // People edit these files: what org.json forgives stays forgiven.
        assertTrue(open("\uFEFF{\"visor\":1}").getOrThrow()!!.first is BackupFile.Plain)
        assertTrue(open("// mine\n{visor: 1, 'import': 'OFF'}\nbye").getOrThrow()!!.first is BackupFile.Plain)
        assertTrue(open("""{"visor":null}""").getOrThrow()!!.first is BackupFile.Plain)
        val text = open("""{"visor":1,"encrypted":"true","saved":"yesterday"}""").getOrThrow()!!
        assertNull((text.first as BackupFile.Encrypted).savedAt)

        suspend fun broken(change: (MutableMap<String, JsonElement>) -> Unit): String {
            val whole = Golden.parse("""{"visor":1,"encrypted":true,"kdf":"PBKDF2WithHmacSHA256","iterations":10000,"salt":"AAAAAAAAAAAAAAAAAAAAAA==","cipher":"AES/GCM/NoPadding","iv":"AAAAAAAAAAAAAAAA","ciphertext":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}""") as JsonObject
            return runCatching { Seams.decrypt(r.backups(), JsonObject(whole.toMutableMap().also(change)).toString(), "a passphrase") }.exceptionOrNull().let { (if (it is InvalidBackupException) "" else "${it!!.javaClass.simpleName} ") + it.message }
        }
        assertEquals("WrongPassphraseException wrong passphrase or damaged backup", broken {})
        assertEquals("WrongPassphraseException wrong passphrase or damaged backup", broken { it["visor"] = JsonPrimitive("1"); it["iterations"] = JsonPrimitive("10000") })
        assertEquals("backup is not encrypted", broken { it["encrypted"] = JsonPrimitive(false) })
        assertEquals("unsupported backup version: 2", broken { it["visor"] = JsonPrimitive(2) })
        assertEquals("unsupported backup version: -1", broken { it["visor"] = JsonPrimitive("x") })
        assertEquals("unsupported KDF: ", broken { it.remove("kdf") })
        assertEquals("unsupported cipher: null", broken { it["cipher"] = JsonNull })
        assertEquals("invalid KDF iterations: -1", broken { it.remove("iterations") })
        assertEquals("invalid KDF iterations: 5", broken { it["iterations"] = JsonPrimitive(5) })
        assertEquals("missing salt", broken { it.remove("salt") })
        assertEquals("invalid base64 in iv", broken { it["iv"] = JsonPrimitive("%") })
        assertEquals("invalid IV length", broken { it["iv"] = JsonPrimitive("AA==") })
        assertEquals("invalid ciphertext length", broken { it["ciphertext"] = JsonPrimitive("AA==") })
    }

    @Test fun `the backup made by 3_6_1 - what is in it, and what it leaves`() = runBlocking {
        val file = File.createTempFile("backup", ".json").apply { writeBytes(Golden::class.java.classLoader!!.getResource("backup-v3.6.1.json")!!.readBytes()) }
        val inside = Seams.decrypt(r.backups(), Seams.open(r.backups(), "file://${file.path}")!!.second, "correct horse battery")
        Golden.check("backup/v3.6.1", inside)
        assertTrue(restore(inside, true).getOrThrow().credentialsRestored)
        Golden.check("backup/v3.6.1-restored", Seams.backup(r.backups(), true)) { Golden.hide(steady(it), "token", Regex("[A-Za-z0-9_-]{22}")) }
    }

    @Test fun `a backup from before - missing parts keep what is here`() {
        r.assistantConfigStore().update { it.copy(model = "kept", liveProvider = Provider.GEMINI) }
        restore("""{"visor":1,"assistant":{"glassesVoice":false},"live":{"glassesHost":true},"notifications":{},"albums":{},"unknown":{"a":[]}}""", false).getOrThrow()
        val c = r.assistantConfigStore().config.value
        assertEquals(listOf("kept", TtsPath.PHONE, Provider.GEMINI), listOf(c.model, c.tts, c.liveProvider))
        assertEquals(LiveWifi.GLASSES, r.liveSettingsStore().settings.value.wifi)
        assertTrue(r.notifyChoice().enabled.value)
        restore("""{"visor":1,"assistant":{"tts":"LATER","liveProvider":"CLAUDE"}}""", false).getOrThrow()
        assertEquals(listOf(TtsPath.PHONE, null), r.assistantConfigStore().config.value.run { listOf(tts, liveProvider) })
    }

    @Test fun `a backup someone edited - types that are not ours`() {
        restore(
            """{"visor":"1","assistant":{"enabled":"false","provider":7,"model":5,"webSearch":1,"memoryMinutes":"30","answerWaitSeconds":20.9,"vision":"no"},
            "notifications":{"enabled":"FALSE","muted":["a",5,true]},"import":"NEVER HEARD","albums":{"photos":3,"together":"true"},
            "live":{"bitrate":"1000000","frameRate":null,"overlays":["GRID",5,"NEW",null],"quality":"NEW","rtmpUrl":12},"pins":["g:a",1],"updates":"false",
            "integrations":[{"url":" "},"x",null,{"url":"http:\/\/127.0.0.1:9\/a","enabled":"false","auth":"NEW","off":["t",2]}],"glasses":[]}""", false,
        ).getOrThrow()
        val c = r.assistantConfigStore().config.value
        assertEquals(listOf(false, Provider.CLAUDE, "5", false, 30, 20, true), c.run { listOf(enabled, provider, model, webSearch, memoryMinutes, answerWaitSeconds, vision) })
        assertEquals(listOf(false, setOf("a", "5", "true")), listOf(r.notifyChoice().enabled.value, r.notifyApps().muted.value))
        assertEquals(listOf(1_000_000, 30, setOf(LiveOverlay.GRID), "12"), r.liveSettingsStore().settings.value.run { listOf(bitrate, frameRate, overlays, rtmpUrl) })
        assertEquals(listOf("g:a", "1"), r.pins().ids.value)
        assertEquals(false, r.updates().enabled.value)
        assertEquals(true, r.albums().together.value)
        val s = r.mcpStore().servers.value.single()
        assertEquals(listOf("http://127.0.0.1:9/a", "http://127.0.0.1:9/a", false, AuthKind.NONE, setOf("t", "2")), s.run { listOf(name, url, enabled, auth, off) })
    }

    @Test fun `a null in a backup is a missing value`() {
        r.assistantConfigStore().update { it.copy(model = "kept") }
        glasses(mapOf("wakeword_enabled" to "true"))
        val end = restore(
            """{"visor":1,"assistant":{"model":null,"instructions":null,"glassesVoice":null},"integrations":[{"name":null,"url":"http://127.0.0.1:9/a","enabled":false,"header":null}],
            "pins":["a",null],"glasses":{"wakeword_enabled":null},"credentials":{"spotify":{"clientId":null},"currentSerial":null}}""", true,
        ).getOrThrow()
        assertEquals(0, end.notWritten)
        assertEquals(listOf("kept", ""), r.assistantConfigStore().config.value.run { listOf(model, instructions) })
        assertEquals(listOf("http://127.0.0.1:9/a", ""), r.mcpStore().servers.value.single().run { listOf(name, header) })
        assertEquals(listOf("a"), r.pins().ids.value)
        assertEquals("", r.spotifySearch().clientId)
    }

    @Test fun `a part of the wrong kind is passed over, the rest comes back`() {
        r.pins().set(listOf("kept"))
        r.notifyApps().restore(setOf("kept"))
        restore(
            """{"visor":1,"assistant":[],"live":"x","albums":5,"pins":{},"integrations":{},"notifications":{"muted":"x","onlyLocked":true},"import":"OFF",
            "credentials":{"identities":{},"toolkit":[],"chatGptPlan":"x","bands":5,"networkClients":[],"metaLogin":7,"developer":[],"spotify":{"clientId":"here"}}}""", true,
        ).getOrThrow()
        assertEquals(listOf("kept"), r.pins().ids.value)
        assertEquals(listOf(setOf("kept"), true), listOf(r.notifyApps().muted.value, r.notifyChoice().onlyLocked.value))
        assertEquals("here", r.spotifySearch().clientId)
    }

    @Test fun `a hand-edited file still means what it says`() = runBlocking {
        val f = File.createTempFile("visor", ".json")
        f.writeText("\uFEFF// don't\n{visor: 1, /* \" */ 'import': 'OFF', # it's\n \"pins\": ['it\\'s \"a\" // b', \"it's \\\"c\\\" \\\\\"]}\n} bye")
        val json = Seams.open(r.backups(), "file://${f.path}")!!.second
        Golden.same("""{"visor":1,"import":"OFF","pins":["it's \"a\" // b","it's \"c\" \\"]}""", json)
    }

    @Test fun `damaged keys - an entry that does not read is passed over`() {
        restore(
            """{"visor":1,"credentials":{"identities":["x",{"serial":"A"},{"serial":"B","glasses_address":"AA:BB:CC:DD:EE:01","private_key_pem":"%%%"},
            {"serial":"C","glasses_address":"AA:BB:CC:DD:EE:02","private_key_pem":"${Base64.getEncoder().encodeToString(pem)}","device_public_key":"%%%","created_at":5}],"currentSerial":7,
            "bands":[{"serial":"B1"},{"serial":"B2","address":"a"}],"developer":{"on":"false","token":""},"networkClients":{"on":"true","clients":[{"name":"n"},{"name":"m","hash":"h","scopes":["a",1]}]},"spotify":{"clientId":12},"metaLogin":{"frla":""}}}""", true,
        ).getOrThrow()
        val b = runBlocking { r.identityStore().all() }.single()
        assertEquals(listOf("C", "5", "", null), b.run { listOf(serial, createdAt, provenance, devicePublicKey) })
        assertEquals("7", runBlocking { r.identityStore().currentSerial() })
        assertEquals(listOf(BandRecord("B2", "a", null, null)), r.bands().all.value)
        assertEquals(listOf("m" to setOf(Scope("a"), Scope("1"))), r.networkClients().all.value.map { it.name to it.scopes })
        assertEquals("12", r.spotifySearch().clientId)
    }

    @Test fun `damaged keys - a toolkit key that does not read costs the toolkit, or its pair, only`() {
        assertTrue(restore("""{"visor":1,"credentials":{"toolkit":{"app_key":"AAAA"},"spotify":{"clientId":"after"}}}""", true).isSuccess)
        assertEquals("after", r.spotifySearch().clientId)
        assertNull(Seams.exportToolkit(r.toolkitStore()))
        val good = """{"authority":"$pkcs8","authority_pub":"01","version":4,"salt":"02","group":"03"}"""
        assertTrue(restore("""{"visor":1,"credentials":{"toolkit":{"allowed":true,"pairs":{"A":{"version":1},"B":$good,"C":5,"D":${good.replace(pkcs8, "AAAA")}}}}}""", true).isSuccess)
        assertEquals(listOf(null, 4L, null, null), listOf("A", "B", "C", "D").map { r.toolkitStore().pair(it)?.version })
        // A key that is null, one that is an object: read as text.
        assertTrue(restore("""{"visor":1,"pins":[{"a":1}]}""", true).isSuccess)
        assertEquals(listOf("{\"a\":1}"), r.pins().ids.value)
    }
}
