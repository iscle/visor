package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.FakeKeystore
import com.macedonga.visor.data.maps.LatLng
import com.macedonga.visor.data.maps.Mode
import com.macedonga.visor.data.maps.OsrmRouter
import com.macedonga.visor.data.phone.OpenMeteo
import com.macedonga.visor.data.phone.Sky
import com.macedonga.visor.domain.model.update.Release
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The plain web services the phone asks: weather, routes, Spotify and the release check. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WebJsonTest {
    private val weather: OpenMeteo get() = OpenMeteo(FakeHttp.ktor)

    @Before fun keys() = FakeKeystore.install()

    private fun failure(work: () -> Any?): String = runCatching(work).exceptionOrNull().let { checkNotNull(it) { "it worked" }.message.orEmpty() }

    // --- Open-Meteo ----------------------------------------------------------

    @Test fun `weather - the place`() = runBlocking {
        FakeHttp.ok("""{"results":[{"name":"Cortina d\/Ampezzo","country":"Italia","latitude":46,"longitude":"12.13","population":5}]}""")
        val p = weather.place("Cortina è", "it")!!
        assertEquals(listOf("Cortina d/Ampezzo, Italia", 46.0, 12.13), listOf(p.name, p.latitude, p.longitude))
        assertEquals("https://geocoding-api.open-meteo.com/v1/search?count=1&format=json&language=it&name=Cortina+%C3%A8", FakeHttp.requests.single().url)
        for (none in listOf("{}", """{"results":null}""", """{"results":[]}""", """{"results":[5]}""", """{"results":{}}""")) {
            FakeHttp.ok(none)
            assertNull(none, weather.place("x", "en"))
        }
        FakeHttp.ok("""{"results":[{"latitude":1,"longitude":2}]}""")
        assertEquals("the name as said", "x", weather.place("x", "en")!!.name)
        FakeHttp.ok("""{"results":[{"name":"Monaco","country":"Monaco","latitude":1,"longitude":2}]}""")
        assertEquals("Monaco", weather.place("x", "en")!!.name)
        FakeHttp.ok("""{"results":[{"name":"N","longitude":2}]}""", "[]", "")
        repeat(3) { assertTrue(runCatching { weather.place("x", "en") }.isFailure) }
        FakeHttp.ok("""{"results":[{"name":null,"country":"C","latitude":1,"longitude":2}]}""")
        assertEquals("a null name is none", "C", weather.place("x", "en")!!.name)
    }

    private val place = OpenMeteo.Place("P", 45.456, -9.0)
    private fun forecast(rain: String = ""","precipitation_probability_max":[10,null,"30"]""", now: String = """"temperature_2m":12""") =
        """{"current":{"time":"2026-03-04T10:15",$now,"apparent_temperature":10.5,"relative_humidity_2m":80.0,"weather_code":"61","is_day":1,"wind_speed_10m":3},
        "hourly":{"time":["2026-03-04T10:00","2026-03-04T11:00","2026-03-04T12:00"],"temperature_2m":[1,2.5,"3"],"weather_code":[0,2,95],"is_day":[1,1,0]},
        "daily":{"time":["2026-03-04","2026-03-05","2026-03-06"],"weather_code":[0,71,45],"temperature_2m_max":[9,8.5,7],"temperature_2m_min":[1,2,-3]$rain}}"""

    @Test fun `weather - the forecast`() = runBlocking {
        FakeHttp.ok(forecast())
        val f = weather.forecast(place, 3)
        assertEquals(listOf("P", 12.0, 10.5, Sky.RAIN, true, 3.0, 80), f.run { listOf(this.place, celsius, feels, sky, day, windKmh, humidity) })
        assertEquals(
            listOf(listOf(LocalDateTime.of(2026, 3, 4, 11, 0), 2.5, Sky.PARTLY_CLOUDY, true), listOf(LocalDateTime.of(2026, 3, 4, 12, 0), 3.0, Sky.THUNDERSTORM, false)),
            f.hours.map { listOf(it.time, it.celsius, it.sky, it.day) },
        )
        assertEquals(
            listOf(listOf(LocalDate.of(2026, 3, 4), 9.0, 1.0, Sky.CLEAR, 10), listOf(LocalDate.of(2026, 3, 5), 8.5, 2.0, Sky.SNOW, null), listOf(LocalDate.of(2026, 3, 6), 7.0, -3.0, Sky.FOG, 30)),
            f.days.map { listOf(it.date, it.high, it.low, it.sky, it.rain) },
        )
        assertTrue(FakeHttp.requests.single().url.startsWith("https://api.open-meteo.com/v1/forecast?latitude=45.46&longitude=-9.00&timezone=auto&forecast_days=3&forecast_hours=6&current="))
        FakeHttp.ok(forecast(rain = ""))
        assertEquals(listOf(null, null, null), weather.forecast(place, 3).days.map { it.rain })
        FakeHttp.ok(forecast(now = """"temperature_2m":null"""))
        assertTrue("no temperature now", runCatching { weather.forecast(place, 3) }.isFailure)
    }

    @Test fun `weather - refused`() {
        fun refused(body: String): String {
            FakeHttp.replies(FakeHttp.Reply(400, body))
            return failure { runBlocking { weather.forecast(place, 1) } }
        }
        assertEquals("Too many / requests", refused("""{"error":true,"reason":"Too many \/ requests"}"""))
        assertEquals("HTTP 400", refused("{}"))
        assertEquals("HTTP 400", refused("<html>"))
        assertEquals("HTTP 400", refused(""))
        assertEquals("a null is no reason", "HTTP 400", refused("""{"reason":null}"""))
        assertEquals("5", refused("""{"reason":5}"""))
    }

    // --- routes --------------------------------------------------------------

    private fun route(body: String, mode: Mode = Mode.WALK) = runBlocking {
        FakeHttp.ok(body)
        OsrmRouter(context, FakeHttp.ktor).route(LatLng(38.5, -120.2), LatLng(43.252, -126.453), mode)
    }

    private val line = "_p~iF~ps|U_ulLnnqC_mqNvxq`@"

    @Test fun `a route`() {
        val r = route(
            """{"code":"Ok","waypoints":[],"routes":[{"geometry":"$line","distance":1000,"duration":"600.5","legs":[{"steps":[
            {"name":"Via Roma \/ 1","distance":300000,"duration":240.4,"maneuver":{"type":"depart","location":[-120.2,38.5]}},
            {"name":"","distance":700000.0,"duration":360,"maneuver":{"type":"turn","modifier":"left","location":["-120.95","40.7"]}},
            {"distance":0,"duration":0,"name":null,"maneuver":{"type":"arrive","modifier":"right"}}]}]}]}""",
            Mode.CAR,
        )
        assertEquals("https://routing.openstreetmap.de/routed-car/route/v1/driving/-120.2,38.5;-126.453,43.252?steps=true&overview=full&geometries=polyline", FakeHttp.requests.single().url)
        assertEquals(listOf(line, 3, 1000.0, 600.5), listOf(r.encoded, r.line.size, r.metres, r.seconds))
        assertEquals(
            listOf(listOf(0, "Via Roma / 1", 0, 0, 0.0, 0), listOf(3, "", 300000, 240, 300000.0, 1), listOf(14, "", 700000, 360, 1000000.0, 1)),
            r.steps.map { listOf(it.direction, it.street, it.metres, it.seconds, it.along, it.index) },
        )
    }

    @Test fun `no route`() {
        assertEquals("NoRoute", failure { route("""{"code":"NoRoute","message":"x"}""") })
        assertEquals("no route", failure { route("{}") })
        for (bad in listOf("", "[]", """{"code":"Ok"}""", """{"code":"Ok","routes":[]}""", """{"code":"Ok","routes":[{"geometry":"$line","distance":1,"duration":1,"legs":[{"steps":[{"name":"x","distance":1,"duration":1}]}]}]}""")) {
            assertTrue(bad, runCatching { route(bad) }.isFailure)
        }
        FakeHttp.replies(FakeHttp.Reply(429, "{}"))
        assertEquals("routing.openstreetmap.de answered 429", failure { runBlocking { OsrmRouter(context, FakeHttp.ktor).route(LatLng(1.0, 2.0), LatLng(3.0, 4.0)) } })
    }

    // --- Spotify -------------------------------------------------------------

    @Test fun `spotify`() = runBlocking {
        val s = reach().spotifySearch()
        s.clientId = "id"
        s.clientSecret = "secret"
        val notes = ArrayList<String>()
        suspend fun ask(vararg r: FakeHttp.Reply): Pair<String, String>? {
            s.clientId = "id" // forgets the token
            notes.clear()
            FakeHttp.replies(*r)
            return s.trackFor("caffè \"nero\"") { notes += it }?.let { it.uri to it.name }
        }
        fun ok(text: String) = FakeHttp.Reply(200, text)
        val token = ok("""{"access_token":"spot\/token","token_type":"Bearer","expires_in":3600}""")
        assertEquals("spotify:track:1" to "Caffè / nero", ask(token, ok("""{"tracks":{"items":[{"uri":"spotify:track:1","name":"Caffè \/ nero","x":1}]}}""")))
        val (first, second) = FakeHttp.requests
        assertEquals("grant_type=client_credentials", first.body)
        assertEquals("Bearer spot/token", second.header("Authorization"))
        // Kept until it nearly ends; without an end it is an hour, with one that does not read as well.
        FakeHttp.ok("""{"tracks":{"items":[]}}""")
        assertNull(s.trackFor("x") { notes += it })
        assertEquals(listOf("Spotify has no track for \"x\""), notes)
        assertNull(ask(ok("""{"access_token":"t","expires_in":"1"}"""), ok("""{"tracks":{"items":[null]}}""")))
        FakeHttp.replies(token, ok("""{"tracks":{"items":[{"uri":5,"name":7}]}}"""))
        assertEquals("the short token was asked again; values as text", "5" to "7", s.trackFor("x") {}?.let { it.uri to it.name })
        assertNull("a null name is none", ask(token, ok("""{"tracks":{"items":[{"uri":"u","name":null}]}}""")))
        assertNull(ask(token, ok("""{"tracks":null}""")))
        assertEquals(1, notes.size)
        assertNull(ask(ok("{}")))
        assertEquals("Spotify search failed: No value for access_token", notes.single())
        assertNull(ask(FakeHttp.Reply(400, """{"error":"invalid_client"}""")))
        assertEquals("Spotify search failed: answered 400: {\"error\":\"invalid_client\"}", notes.single())
    }

    // --- releases ------------------------------------------------------------

    @Test fun `the latest release`() {
        fun latest(reply: FakeHttp.Reply): Any? {
            FakeHttp.replies(reply)
            return runBlocking { Private.suspending(reach().updates(), "latest") }
        }
        fun of(body: String) = latest(FakeHttp.Reply(200, body))
        assertEquals(
            Release("4.1.0", "https://x.test/visor.apk"),
            of("""{"tag_name":"v4.1.0","html_url":"https:\/\/x.test\/r","assets":[{"name":"notes.txt","browser_download_url":"n"},{"name":"visor.apk","browser_download_url":"https:\/\/x.test\/visor.apk"}],"draft":false}"""),
        )
        assertEquals("https://api.github.com/repos/macedonga/visor/releases/latest", FakeHttp.requests.single().url)
        for (none in listOf("[]", "null", "{}", "[{}]")) assertEquals(none, Release("4.1", "u"), of("""{"tag_name":"4.1","html_url":"u","assets":$none}"""))
        assertEquals(Release("4.1", "u"), of("""{"tag_name":4.1,"html_url":"u"}"""))
        assertEquals("an apk without its address", Release("4.1", ""), of("""{"tag_name":"4.1","html_url":"u","assets":[{"name":"a.apk"}]}"""))
        assertEquals("one bad asset", Release("1", "a"), of("""{"tag_name":"v1","html_url":"u","assets":["x",{"name":"a.apk","browser_download_url":"a"}]}"""))
        for (bad in listOf("{}", "", "[]", """{"tag_name":"v1"}""", """{"tag_name":null,"html_url":"u"}""")) assertTrue(bad, runCatching { of(bad) }.isFailure)
        assertNull(latest(FakeHttp.Reply(403, """{"message":"rate limit"}""")))
    }
}
