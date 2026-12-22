package com.macedonga.visor

import android.Manifest.permission.*
import android.app.Application
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.account.DefaultAccountLinkRepository
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.identity.MetaGraph
import com.macedonga.visor.data.identity.MetaPost
import com.macedonga.visor.data.identity.TrustLedger
import com.macedonga.visor.data.identity.token.LinkedAccounts
import com.macedonga.visor.data.identity.token.MetaAuth
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.data.internet.BloksRelay
import com.macedonga.visor.data.internet.DataFetcher
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.internet.PhoneHttpRelay
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.maps.LatLng
import com.macedonga.visor.data.maps.MapsConstellation
import com.macedonga.visor.data.maps.Navigation
import com.macedonga.visor.data.maps.OsrmRouter
import com.macedonga.visor.data.maps.PlaceSearch
import com.macedonga.visor.data.maps.encodePolyline
import com.macedonga.visor.data.phone.PhonePosition
import com.macedonga.visor.data.toolkit.BriefingCards
import com.macedonga.visor.data.toolkit.DatLayout
import com.macedonga.visor.data.webapps.Panels
import com.macedonga.visor.domain.model.account.LinkOutcome
import com.macedonga.visor.domain.model.account.LinkedAccountType
import com.macedonga.visor.json.holdToken
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the services that fetch something send, whole messages against recorded.txt. Nothing leaves the machine: see [FakeHttp]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class OnlineBytesTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val log by lazy { DefaultEventLogRepository(app) }
    private val requests = DefaultRequestLogRepository()
    private fun online(reply: (FakeHttp.Request) -> FakeHttp.Reply) = FakeHttp.start(reply)
    private fun offline() = online { throw IOException("offline") }
    private fun allow(vararg p: String) = shadowOf(app).grantPermissions(*p)
    private fun gunzip(b: ByteArray) = GZIPInputStream(ByteArrayInputStream(b)).readBytes()
    private fun Map<Int, List<Any>>.bytes(field: Int) = getValue(field).single() as ByteArray

    @Before
    fun setUp() { Locale.setDefault(Locale.US); offline() }

    @After
    fun tearDown() = FakeHttp.stop()

    private fun loggedIn(): DefaultLoginRepository {
        FakeKeystore.install()
        return DefaultLoginRepository(app, OwnDisk().stores, log, MetaPost(FakeHttp.ktor) { "Meta" }, MetaAuth(MetaPost(FakeHttp.ktor) { "Meta" }), testScopes(), Dispatchers.Default, Dispatchers.IO).also { it.source.finishToken("saved") ; token(it) }
    }

    // The token a run already holds, so no /login exchange is needed, nor the app token a build without secrets lacks.
    private fun token(login: DefaultLoginRepository) =
        login.source.holdToken(Token("T"))

    // --- web requests ---

    @Test
    fun `a web request of a web app`() = lineTest { line ->
        val relay = PhoneHttpRelay(requests, log, FakeHttp.client, testScopes())
        fun request(url: String, rest: ByteArray = ByteArray(0)) = Pb.text(2, url) + Pb.bytes(5, Pb.text(1, "Accept") + Pb.text(2, "x/y")) + rest
        relay.handle(message(0x8001, 41111, 8, request("ftp://a.b")), line.mux); line.pinNext("relay not http")
        relay.handle(message(0x8001, 41111, 8, request("https://a.b/1")), line.mux); line.pinNext("relay offline")
        relay.handle(message(0x8001, 41111, 8, byteArrayOf(1)), line.mux); line.pinNext("relay unreadable")
        var seen: FakeHttp.Request? = null
        online { seen = it; FakeHttp.Reply(200, ByteArray(1500) { 7 }, listOf("X-A" to "1", "X-B" to "2", "X-A" to "3"), "Fine") }
        relay.handle(message(0x8001, 41111, 8, request("https://a.b/1")), line.mux)
        for (part in listOf("head", "body 1", "body 2", "end")) line.pinNext("relay $part")
        assertEquals("https://a.b/1 GET {Accept=x/y} ", seen!!.run { "$url $method $headers $body" })
        online { seen = it; FakeHttp.Reply(404, ByteArray(0), emptyList(), "") }
        relay.handle(message(0x8001, 41111, 8, request("https://a.b/2", Pb.int(6, 1) + Pb.text(7, "POST"))), line.mux)
        relay.handle(message(0x8001, 41111, 9, "a=".toByteArray()), line.mux)
        relay.handle(message(0x8001, 41111, 10, "1".toByteArray()), line.mux)
        for (part in listOf("head", "end")) line.pinNext("relay post $part")
        assertEquals("https://a.b/2 POST {Accept=x/y} a=1", seen!!.run { "$url $method $headers $body" })
    }

    @Test
    fun `data the glasses fetch`() = lineTest { line ->
        val fetcher = DataFetcher(app, log, requests, FakeHttp.client, testScopes())
        suspend fun ask(url: String, rest: ByteArray = ByteArray(0)) = line.ask(fetcher, DataFetcher.SVC, 0, Pb.text(1, url) + rest)
        ask("gopher://x"); line.pinNext("fetch unknown scheme")
        ask("https://a.b/1"); line.pinNext("fetch offline")
        online { FakeHttp.Reply(404) }
        ask("https://a.b/1"); line.pinNext("fetch 404")
        online { FakeHttp.Reply(200, ByteArray(1500) { 7 }, listOf("Content-Length" to "1500")) }
        ask("https://a.b/1"); for (i in 1..3) line.pinNext("fetch plain $i")
        ask("https://a.b/1", Pb.int(4, 4000)); for (i in 1..2) line.pinNext("fetch big chunk $i")
        online { FakeHttp.Reply(200, byteArrayOf(1, 2)) }
        ask("https://a.b/1"); for (i in 1..2) line.pinNext("fetch no length $i")
        // Not an image, so it goes as it came, deflated.
        online { FakeHttp.Reply(200, ByteArray(300) { 7 }) }
        val scale = Pb.bytes(3, Pb.bytes(1, Pb.int(1, 10) + Pb.int(2, 10)))
        ask("https://a.b/1", scale); for (i in 1..2) line.pinNext("fetch to scale $i")
        ask("https://a.b/1", scale + Pb.int(2, 1))
        line.next().payload.let { p ->
            val data = Pb.read(p).bytes(1)
            assertArrayEquals(Pb.bytes(1, data) + Pb.int(2, 1) + Pb.int(3, data.size.toLong()), p)
            assertArrayEquals(ByteArray(300) { 7 }, InflaterInputStream(ByteArrayInputStream(data)).readBytes())
        }
        line.pinNext("fetch deflated end")
        Table.at("mms") { _, _ -> null }.file = "picture".toByteArray()
        ask("sgmessaging://phone?uri=content%3A%2F%2Fmms%2Fpart%2F1&mimeType=image%2Fjpeg"); for (i in 1..2) line.pinNext("fetch from the phone $i")
    }

    // --- maps ---

    private val location get() = app.getSystemService(LocationManager::class.java)
    private fun standAt(lat: Double, lng: Double) = shadowOf(location).setLastKnownLocation(
        LocationManager.GPS_PROVIDER,
        Location(LocationManager.GPS_PROVIDER).apply { latitude = lat; longitude = lng; accuracy = 5f; time = System.currentTimeMillis(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos() },
    )
    private fun withLocation() {
        allow(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        location.allProviders.filter { it != LocationManager.GPS_PROVIDER }.forEach { shadowOf(location).removeProvider(it) }
        shadowOf(location).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
    }

    private val places = """[
        {"osm_type":"node","osm_id":1,"lat":"45.001","lon":"9.0","name":"Bar Uno","category":"amenity","type":"fast_food",
         "address":{"road":"Via Roma","house_number":"3","city":"Milano","postcode":"20100","country":"Italia"},"extratags":{"phone":"+39 1"}},
        {"osm_type":"way","osm_id":2,"lat":"45.0","lon":"9.001","name":"","category":"place","type":"house","address":{"road":"Via Due"}},
        {"osm_type":"way","osm_id":3,"lat":"x","lon":"9.001","name":"No place"}]"""

    @Test
    fun `places found, with and without the phone's position`() = lineTest { line ->
        val search = PlaceSearch(PhonePosition(app), requests, log, FakeHttp.ktor, testScopes())
        suspend fun ask(query: String, rest: ByteArray = ByteArray(0)) = line.ask(search, PlaceSearch.SVC, 1, Pb.text(1, query) + rest)
        ask("bar"); line.pinNext("places offline")
        online { FakeHttp.Reply("no json") }
        ask("bad").also { line.next().let { m -> Pb.read(m.payload).let { f -> assertArrayEquals(Pb.int(1, 1) + Pb.bytes(3, f.bytes(3)) + Pb.int(4, 0), m.payload) } } }
        online { FakeHttp.Reply(places) }
        ask(""); line.pinNext("places, no words")
        ask("bar", Pb.int(5, 1)); line.pinNext("places prewarmed")
        ask("bar"); line.pinNext("places without a position")
        withLocation(); standAt(45.0, 9.0)
        ask("bar"); line.pinNext("places near")
        line.ask(search, PlaceSearch.SVC, 3); line.pinNext("places media")
    }

    // Three points north along 9.0 east, about 111 m apart.
    private val route = """{"code":"Ok","routes":[{"distance":222.0,"duration":160.0,"geometry":"${(listOf(LatLng(45.0, 9.0), LatLng(45.001, 9.0), LatLng(45.002, 9.0))).encodePolyline(1e5).replace("\\", "\\\\")}",
        "legs":[{"steps":[
        {"name":"Via Roma","distance":111.0,"duration":80.0,"maneuver":{"type":"depart","location":[9.0,45.0]}},
        {"name":"","distance":111.0,"duration":80.0,"maneuver":{"type":"turn","modifier":"left","location":[9.0,45.001]}},
        {"name":"","distance":0.0,"duration":0.0,"maneuver":{"type":"arrive","modifier":"right","location":[9.0,45.002]}}]}]}]}"""

    private fun navigation(glasses: DefaultGlassesRepository): Navigation {
        val position = PhonePosition(app); val router = OsrmRouter(app, FakeHttp.ktor)
        return Navigation(app, { glasses }, position, router, requests, { MapsConstellation(app, position, router, log, testScopes()) }, log, testScopes())
    }

    private val routeRequest = Pb.int(1, 0) + Pb.bytes(2, Pb.bytes(1, Pb.text(1, "Duomo") + Pb.bytes(4, double(1, 45.002) + double(2, 9.0))) + Pb.text(2, "q1"))
    private fun double(field: Int, value: Double) =
        byteArrayOf((field * 8 + 1).toByte()) + ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array()

    /** The next message of [type] whose state and navigator are as given: ticks that say anything else are skipped. */
    private suspend fun Line.nav(type: Long, state: Long? = null, navigator: Long? = null): Dx {
        while (true) {
            val m = next(); val f = Pb.read(m.payload)
            if (f.getValue(1).single() != type) continue
            if (state == null) return m
            val update = Pb.read(f.bytes(5))
            if (update.getValue(1).single() == state && update.getValue(13).single() == navigator) return m
        }
    }

    private suspend fun navTest(body: suspend CoroutineScope.(Line, Navigation) -> Unit, scope: CoroutineScope, line: Line) {
        val (glasses, _) = scope.connected(line)
        scope.body(line, navigation(glasses))
    }

    @Test
    fun `a route asked for and refused`() = lineTest { line ->
        navTest({ _, nav ->
            val starting = Job()
            nav.start(CoroutineScope(coroutineContext + starting)); line.pinNext("nav hello"); starting.cancel()
            line.ask(nav, Navigation.SVC, 2, routeRequest); line.pinNext("nav no position")
            withLocation(); standAt(45.0, 9.0)
            line.ask(nav, Navigation.SVC, 2, routeRequest); line.pinNext("nav no route")
            line.ask(nav, Navigation.SVC, 2, Pb.int(1, 13)); line.pinNext("nav keep alive")
            line.ask(nav, Navigation.SVC, 2, Pb.int(1, 14))
        }, this, line)
    }

    @Test
    fun `guided to the end of a route`() = lineTest { line ->
        navTest({ _, nav ->
            withLocation(); standAt(45.0, 9.0); online { FakeHttp.Reply(route) }
            line.ask(nav, Navigation.SVC, 2, routeRequest); line.pinNext("nav route")
            line.ask(nav, Navigation.SVC, 2, Pb.int(1, 2)); line.pinNext("nav started")
            line.ask(nav, Navigation.SVC, 2, routeRequest); line.nav(1).pinned("nav route while guiding")
            line.nav(3, state = 1, navigator = 1).pinned("nav on route")
            line.nav(8).pinned("nav maneuver", "8.2" to { Regex("HNNAV-[0-9a-f]{8}").matches(String(it)) })
            standAt(45.0005, 9.001)
            line.nav(3, state = 1, navigator = 2).pinned("nav off route")
            standAt(45.002, 9.0)
            line.nav(3, state = 3, navigator = 5).pinned("nav arrived")
        }, this, line)
    }

    @Test
    fun `sent another way after ten seconds off the route, and stopped`() = lineTest { line ->
        navTest({ _, nav ->
            withLocation(); standAt(45.0, 9.0); online { FakeHttp.Reply(route) }
            line.ask(nav, Navigation.SVC, 2, routeRequest); line.next()
            line.ask(nav, Navigation.SVC, 2, Pb.int(1, 2))
            standAt(45.0005, 9.001); offline()
            line.nav(3, state = 1, navigator = 4).pinned("nav rerouting")
            line.nav(7).pinned("nav no other way")
            online { FakeHttp.Reply(route) }
            line.nav(7).pinned("nav another way")
            standAt(45.0, 9.0)
            line.ask(nav, Navigation.SVC, 2, Pb.int(1, 6))
            line.nav(3, state = 2, navigator = 5).pinned("nav stopped")
        }, this, line)
    }

    // --- Meta ---

    private val identity = """{"access_token":"AT","user_id":"42","app_id":"7","account_id":"9","name":"Ann","profile_picture_url":"https://p","is_employee":false,"is_test_user":true,"analytics_claim":"c"}"""

    private fun meta(tokens: String, metadata: String): (FakeHttp.Request) -> FakeHttp.Reply = { r ->
        FakeHttp.Reply(
            when {
                "app_token_exchange" in r.url -> identity
                "MetaLinkedAccounts" in r.body -> """{"data":{"wearable_linked_accounts":[{"obfuscated_id":"o1","account_type":"FACEBOOK","display_name":"Ann","is_enabled_for_wearable":true}]}}"""
                "MetaLinkedAccountAccess" in r.body -> """{"data":{"fx_ar_linked_access_and_first_party_token_from_obid":$tokens}}"""
                else -> metadata
            },
        )
    }

    @Test
    fun `the Meta account and a linked one`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val linking = DefaultAccountLinkRepository(glasses, loggedIn(), log, MetaAuth(MetaPost(FakeHttp.ktor) { "Meta" }), LinkedAccounts(MetaGraph(MetaPost(FakeHttp.ktor) { "Meta" })), TrustLedger(log, DefaultOwnedPairsRepository(Files.createTempDirectory("pair").toFile(), KeystoreSealer(), Dispatchers.IO)), ioDispatcher = Dispatchers.IO)
        val present = async { linking.metaPresent() }
        line.pinNext("account present", "1" to ::isUuidText); session.say(DefaultAccountLinkRepository.SVC, 26, Pb.int(2, 1))
        assertEquals(true, present.await())

        online(meta("""{"token":"FB","first_party_token":"FP"}""", """{"data":{"viewer":{"actor":{"id":"5","name":"Ann"}}}}"""))
        val sync = async { linking.syncMeta() }
        line.pinNext("account sync", "1" to ::isUuidText, "12" to ::isUuidText); session.say(DefaultAccountLinkRepository.SVC, 13, Pb.int(2, 1))
        assertEquals(LinkOutcome.LINKED, sync.await())

        suspend fun linked(name: String) {
            val done = async { linking.syncLinked(LinkedAccountType.FACEBOOK) }
            line.pinNext("account linked, $name", "1" to ::isUuidText); session.say(DefaultAccountLinkRepository.SVC, 14, Pb.int(2, 1))
            assertEquals(LinkOutcome.LINKED, done.await())
        }
        linked("both tokens")
        online(meta("""{"token":"FB"}""", """{"data":{"viewer":{"actor":{"id":"5","name":"Ann"}}}}""")); linked("one token")
        online(meta("""{"token":"FB"}""", "{}")); linked("no ids")
    }

    private fun card(id: String, detail: String) =
        """{"app":"a.b","id":"$id","name":"Card $id","icon":"star","payload":"{\"layout\":{\"bloks_payload\":{\"tree\":{\"r\":{}}}}}","detail":"$detail"}"""

    private fun cards(vararg card: String): BriefingCards {
        File(app.filesDir, "briefing_cards.json").writeText(card.joinToString(",", "[", "]"))
        return BriefingCards(app, DatLayout())
    }

    @Test
    fun `the Briefing panel`() = lineTest { line ->
        val login = loggedIn()
        val host = Pb.bytes(2, Pb.int(1, 1) + Pb.text(4, "v1") + Pb.text(5, "d1"))
        Panels(app, { login }, cards(), requests, log, testScopes()).let { panels ->
            line.ask(panels, Panels.SVC, 1); line.pinNext("panel enabled")
            line.ask(panels, Panels.SVC, 3); line.pinNext("panel prewarm")
            line.ask(panels, Panels.SVC, 0, host); line.pinNext("panel offline")
        }
        online {
            FakeHttp.Reply(
                """{"data":{"xfb_glanceables":{"preview":"pv","fresh_ttl":100,"ttl":200,"l1_payload_list":[{"id":"w","payload":"{}","content_hash":"h1"}],
                "all_glanceables":[{"id":"w","name":"Weather","enabled":true,"icon_uri":"i"},{"id":"s","name":"Stocks"}]}}}""",
            )
        }
        suspend fun opened(name: String, cards: BriefingCards) {
            line.ask(Panels(app, { login }, cards, requests, log, testScopes()), Panels.SVC, 0, host)
            val m = line.next()
            val f = Pb.read(m.payload)
            // The time it took, as a float.
            val stats = still(f.bytes(3), "3") { true }
            val data = f.bytes(10)
            val gz = (Pb.read(data).getValue(1).single() as ByteArray)
            val rest = data.copyOfRange(Pb.bytes(1, gz).size, data.size)
            assertArrayEquals(Pb.int(1, 0) + Pb.int(2, 5) + Pb.bytes(3, f.bytes(3)) + Pb.bytes(10, Pb.bytes(1, gz) + rest), m.payload)
            pin("panel $name, stats", stats); pin("panel $name, cards", gunzip(gz)); pin("panel $name, list", rest)
        }
        opened("from Meta", cards())
        opened("with an app's", cards(card("1", "")))
        offline()
        opened("an app's alone", cards(card("1", "{}")))
    }

    @Test
    fun `Bloks screens and clicks`() = lineTest { line ->
        val login = loggedIn()
        val cards = cards(card("1", """{\"k\":1}"""))
        val key = cards.all.value.single().key
        val relay = BloksRelay(app, { login }, cards, requests, log, testScopes())
        fun ask(id: String, params: String = "{}") = Pb.bytes(1, Pb.text(1, "v1") + Pb.bytes(3, Pb.text(1, "d") + Pb.text(2, "x"))) + Pb.text(3, id) + Pb.bytes(4, Pb.text(1, "params") + Pb.text(2, params))
        suspend fun answered(name: String, type: Int) {
            val m = line.next(); val gz = Pb.read(m.payload).bytes(1)
            assertEquals(type, m.type); assertArrayEquals(Pb.bytes(1, gz), m.payload)
            pin("bloks $name", gunzip(gz))
        }
        line.ask(relay, BloksRelay.SVC, 9, ask("com.bloks.fox_edge.x")); line.pinNext("bloks fox edge")
        line.ask(relay, BloksRelay.SVC, 9, ask("com.x")); line.pinNext("bloks offline")
        line.ask(relay, BloksRelay.SVC, 11, ask(DatLayout.CARD_CLICK, """{"server_params":{"card":"$key","id":"e1"}}""")); answered("click", 12)
        line.ask(relay, BloksRelay.SVC, 9, ask("x.GlanceablesDetailQuery", """{"data_type":"$key"}""")); answered("an app's card", 10)
        online { FakeHttp.Reply("""{"data":{"q":{"bundle":"{\"a\":1}"}}}""") }
        line.ask(relay, BloksRelay.SVC, 9, ask("com.x")); answered("from Meta", 10)
    }
}
