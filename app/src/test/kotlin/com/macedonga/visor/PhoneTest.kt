package com.macedonga.visor

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.assistant.NowPlaying
import com.macedonga.visor.data.assistant.PhoneDone
import com.macedonga.visor.data.phone.CompanionDevice
import com.macedonga.visor.data.phone.OpenMeteo
import com.macedonga.visor.data.phone.PhoneActions
import com.macedonga.visor.data.phone.Sky
import com.macedonga.visor.domain.model.assistant.MediaControl
import com.macedonga.visor.entry.EntryComponents
import com.macedonga.visor.presentation.settings.icon
import dagger.hilt.android.EntryPointAccessors
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the assistant learns from and does on the phone: the weather, and what plays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhoneTest {
    private val weather: OpenMeteo get() = OpenMeteo(FakeHttp.ktor)

    private val app by lazy { ApplicationProvider.getApplicationContext<VisorApp>() }
    private val reach by lazy { EntryPointAccessors.fromApplication(app, AppReach::class.java) }

    // ---- The weather ----

    private val asked get() = FakeHttp.requests.map { it.url }

    /** Every address answers [body]. */
    private fun answer(code: Int, body: String) = FakeHttp.start { FakeHttp.Reply(code, body) }

    @After fun offline() = FakeHttp.stop()

    @Test fun `a place by name, with its country`() = runBlocking {
        answer(200, """{"results":[{"name":"Skopje","country":"North Macedonia","latitude":42.0,"longitude":21.43}]}""")
        assertEquals(Triple("Skopje, North Macedonia", 42.0, 21.43), weather.place("skop je", "en")!!.run { Triple(name, latitude, longitude) })
        assertEquals(listOf("https://geocoding-api.open-meteo.com/v1/search?count=1&format=json&language=en&name=skop+je"), asked)
        answer(200, """{"results":[{"name":"Singapore","country":"Singapore","latitude":1,"longitude":103}]}""")
        assertEquals("Singapore", weather.place("singapore", "en")!!.name)
        answer(200, "{}")
        assertEquals(null, weather.place("nowhere", "en"))
    }

    @Test fun `the forecast, its missing rain left unknown`() = runBlocking {
        val times = (10..17).map { "\"2026-05-01T$it:00\"" }
        answer(
            200,
            """{"current":{"time":"2026-05-01T11:15","temperature_2m":20.5,"apparent_temperature":19,"relative_humidity_2m":40,"weather_code":2,"is_day":1,"wind_speed_10m":7.5},
            "hourly":{"time":$times,"temperature_2m":[1,2,3,4,5,6,7,8],"weather_code":[0,0,61,0,0,0,0,0],"is_day":[1,1,1,0,0,0,0,0]},
            "daily":{"time":["2026-05-01","2026-05-02"],"weather_code":[95,3],"temperature_2m_max":[22,23],"temperature_2m_min":[11,12],"precipitation_probability_max":[30,null]}}""",
        )
        val f = weather.forecast(OpenMeteo.Place("Skopje", 42.0, 21.434), 2)
        assertTrue(asked.single(), "latitude=42.00&longitude=21.43&timezone=auto&forecast_days=2&forecast_hours=6&" in asked.single())
        assertEquals(listOf("Skopje", 20.5, 19.0, Sky.PARTLY_CLOUDY, true, 7.5, 40), f.run { listOf(place, celsius, feels, sky, day, windKmh, humidity) })
        assertEquals((12..16).toList(), f.hours.map { it.time.hour })
        assertEquals(Triple(3.0, Sky.RAIN, true), f.hours[0].run { Triple(celsius, sky, day) })
        assertEquals(listOf(30, null), f.days.map { it.rain })
        assertEquals(listOf(LocalDate.of(2026, 5, 1), 22.0, 11.0, Sky.THUNDERSTORM), f.days[0].run { listOf(date, high, low, sky) })
        // No probabilities at all.
        answer(200, """{"current":{"time":"2026-05-01T11:15","temperature_2m":1,"apparent_temperature":1,"relative_humidity_2m":1,"weather_code":2,"is_day":0,"wind_speed_10m":1},
            "hourly":{"time":[]},"daily":{"time":["2026-05-01"],"weather_code":[0],"temperature_2m_max":[1],"temperature_2m_min":[1]}}""")
        assertEquals(listOf(null), weather.forecast(OpenMeteo.Place("x", 0.0, 0.0), 1).days.map { it.rain })
    }

    @Test fun `a refusal in the weather's own words`() = runBlocking {
        answer(400, """{"error":true,"reason":"Too many days"}""")
        assertEquals("Too many days", runCatching { weather.place("x", "en") }.exceptionOrNull()?.message)
        answer(502, "<html>")
        assertEquals("HTTP 502", runCatching { weather.place("x", "en") }.exceptionOrNull()?.message)
    }

    @Test fun `the sky by its code`() {
        val codes = mapOf(
            Sky.CLEAR to listOf(0, 1), Sky.PARTLY_CLOUDY to listOf(2), Sky.CLOUDY to listOf(3, 99 + 1), Sky.FOG to listOf(45, 48), Sky.DRIZZLE to listOf(51, 57),
            Sky.RAIN to listOf(61, 67, 80, 82), Sky.SNOW to listOf(71, 77, 85, 86), Sky.THUNDERSTORM to listOf(95, 99),
        )
        for ((sky, list) in codes) assertEquals(List(list.size) { sky }, list.map { Sky.of(it) })
    }

    // ---- What plays ----

    /** An app with a launcher icon and a media session in [state]. */
    private fun session(pkg: String, state: Int, title: String, artist: String? = null, albumArtist: String? = null) {
        val activity = ComponentName(pkg, "$pkg.Main")
        shadowOf(app.packageManager).run {
            addActivityIfNotPresent(activity)
            addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER); addCategory(Intent.CATEGORY_DEFAULT) })
        }
        val controller = MediaController(app, MediaSession(app, pkg).sessionToken)
        shadowOf(controller).run {
            setPackageName(pkg)
            setPlaybackState(PlaybackState.Builder().setState(state, 0, 1f).build())
            setMetadata(
                MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .apply { artist?.let { putString(MediaMetadata.METADATA_KEY_ARTIST, it) }; albumArtist?.let { putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, it) } }.build(),
            )
        }
        shadowOf(app.getSystemService(MediaSessionManager::class.java)).addController(controller)
    }

    @Test fun `what plays is the session that plays, else the first`() {
        val phone = PhoneActions(app, CompanionDevice(app), EntryComponents(app), reach.theSpotifySearch(), OwnDisk().stores, mainDispatcher = Dispatchers.Main)
        assertEquals(NowPlaying.Unknown("nothing is playing"), phone.nowPlaying())
        session("com.example.radio", PlaybackState.STATE_PAUSED, "News", albumArtist = "Radio")
        assertEquals(listOf("News", "Radio", false), (phone.nowPlaying() as NowPlaying.Known).run { listOf(title, artist, playing) })
        session("com.example.music", PlaybackState.STATE_PLAYING, "Song", "Ada", "Band")
        assertEquals(listOf("Song", "Ada", true), (phone.nowPlaying() as NowPlaying.Known).run { listOf(title, artist, playing) })
    }

    @Test fun `an app that is not there is said by name`() = runBlocking {
        val phone = PhoneActions(app, CompanionDevice(app), EntryComponents(app), reach.theSpotifySearch(), OwnDisk().stores, mainDispatcher = Dispatchers.Main)
        assertEquals(PhoneDone.Failed("", "there is no app called Tunes on the phone"), phone.play("x", "Tunes"))
        assertEquals(PhoneDone.Failed("", "no app was named and none played lately; ask which one"), phone.play("x", ""))
        assertEquals(PhoneDone.Failed("", "nothing is playing"), phone.control(MediaControl.RESTART))
        assertEquals(PhoneDone.Played(""), phone.control(MediaControl.PAUSE))
        Unit
    }
}
