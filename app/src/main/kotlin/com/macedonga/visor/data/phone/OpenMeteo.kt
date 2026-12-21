package com.macedonga.visor.data.phone

import androidx.annotation.StringRes
import com.macedonga.visor.R
import com.macedonga.visor.data.http.call
import com.macedonga.visor.data.http.send
import com.macedonga.visor.data.http.text
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.kit.protocol.LayoutIconName
import io.ktor.client.HttpClient
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The weather from Open-Meteo (open-meteo.com): free, with no key and no account. Blocking: call it off the main thread. */
@Singleton
class OpenMeteo @Inject constructor(private val http: HttpClient) {
    class Place(val name: String, val latitude: Double, val longitude: Double)
    class Hour(val time: LocalDateTime, val celsius: Double, val sky: Sky, val day: Boolean)
    class Day(val date: LocalDate, val high: Double, val low: Double, val sky: Sky, val rain: Int?)
    class Forecast(
        val place: String,
        val celsius: Double,
        val feels: Double,
        val sky: Sky,
        val day: Boolean,
        val windKmh: Double,
        val humidity: Int,
        val hours: List<Hour>,
        val days: List<Day>,
    )

    @Serializable
    private class Places(@Serializable(LooseList::class) val results: List<Found> = emptyList())

    @Serializable
    private class Found(
        @Serializable(LooseString::class) val name: String = "",
        @Serializable(LooseString::class) val country: String = "",
        val latitude: Double? = null,
        val longitude: Double? = null,
    )

    // Every number is read as a double, codes too: a null fails the forecast rather than count as a 0.
    @Serializable
    private class Answer(val current: Current, val hourly: Hourly, val daily: Daily)

    @Serializable
    private class Current(
        val time: String,
        @SerialName("temperature_2m") val celsius: Double,
        @SerialName("apparent_temperature") val feels: Double,
        @SerialName("relative_humidity_2m") val humidity: Double,
        @SerialName("weather_code") val code: Double,
        @SerialName("is_day") val day: Double,
        @SerialName("wind_speed_10m") val wind: Double,
    )

    @Serializable
    private class Hourly(
        val time: List<String>,
        @SerialName("temperature_2m") val celsius: List<Double> = emptyList(),
        @SerialName("weather_code") val code: List<Double> = emptyList(),
        @SerialName("is_day") val day: List<Double> = emptyList(),
    )

    @Serializable
    private class Daily(
        val time: List<String>,
        @SerialName("weather_code") val code: List<Double> = emptyList(),
        @SerialName("temperature_2m_max") val high: List<Double> = emptyList(),
        @SerialName("temperature_2m_min") val low: List<Double> = emptyList(),
        @SerialName("precipitation_probability_max") val rain: List<Double?>? = null,
    )

    /** What Open-Meteo says went wrong: `{"error": true, "reason": "..."}`. */
    @Serializable
    private class Refusal(@Serializable(LooseString::class) val reason: String = "")

    /** The town or city [name] the wearer said, named in [language], or null when Open-Meteo knows none. */
    suspend fun place(name: String, language: String): Place? {
        val answer = get(
            "https://geocoding-api.open-meteo.com/v1/search?count=1&format=json&language=$language&name=" + URLEncoder.encode(
                name,
                "UTF-8"
            )
        )
        val found = VisorJson.decodeFromString<Places>(answer).results.firstOrNull() ?: return null
        val label = listOf(found.name, found.country).filter { it.isNotBlank() }.distinct()
            .joinToString(", ")
        return Place(
            label.ifEmpty { name },
            checkNotNull(found.latitude) { "no latitude" },
            checkNotNull(found.longitude) { "no longitude" })
    }

    /** Now, the next [HOURS] hours and [days] days from today at [place], in its own time zone. */
    suspend fun forecast(place: Place, days: Int): Forecast {
        val text = get(
            "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&timezone=auto&forecast_days=%d&forecast_hours=%d".format(
                Locale.ROOT, place.latitude, place.longitude, days, HOURS + 1,
            ) +
                    "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day,wind_speed_10m" +
                    "&hourly=temperature_2m,weather_code,is_day" +
                    "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max",
        )
        val answer = VisorJson.decodeFromString<Answer>(text)
        val now = answer.current
        val at = LocalDateTime.parse(now.time)
        val hours = answer.hourly.run {
            time.mapIndexed { i, t ->
                Hour(
                    LocalDateTime.parse(t),
                    celsius[i],
                    Sky.of(code[i].toInt()),
                    day[i].toInt() == 1
                )
            }
        }.filter { it.time.isAfter(at) }.take(HOURS)
        val dayList = answer.daily.run {
            time.mapIndexed { i, t ->
                Day(
                    LocalDate.parse(t),
                    high[i],
                    low[i],
                    Sky.of(code[i].toInt()),
                    rain?.getOrNull(i)?.toInt()
                )
            }
        }
        return Forecast(
            place.name,
            now.celsius,
            now.feels,
            Sky.of(now.code.toInt()),
            now.day.toInt() == 1,
            now.wind,
            now.humidity.toInt(),
            hours,
            dayList,
        )
    }

    private suspend fun get(url: String): String {
        val answer = http.send(url, TIMEOUT_MS, TIMEOUT_MS)
        val code = answer.status.value
        val body = answer.text()
        if (code !in 200..299) error(
            runCatching { VisorJson.decodeFromString<Refusal>(body).reason }.getOrNull()
                ?.ifBlank { null } ?: "HTTP $code")
        return body
    }

}

private const val HOURS = 5
private const val TIMEOUT_MS = 10_000L

/** The sky as the Display draws it, from a WMO weather code. [words] is for the model, [label] for the wearer. */
enum class Sky(
    val words: String,
    @StringRes val label: Int,
    private val dayIcon: LayoutIconName,
    private val nightIcon: LayoutIconName
) {
    CLEAR(
        "clear",
        R.string.sky_clear,
        LayoutIconName.WEATHER_SUNNY,
        LayoutIconName.WEATHER_NIGHT_CLEAR
    ),
    PARTLY_CLOUDY(
        "partly cloudy",
        R.string.sky_partly_cloudy,
        LayoutIconName.WEATHER_PARTLY_CLOUDY,
        LayoutIconName.WEATHER_NIGHT_PARTLY_CLOUDY
    ),
    CLOUDY(
        "cloudy",
        R.string.sky_cloudy,
        LayoutIconName.WEATHER_CLOUDY,
        LayoutIconName.WEATHER_NIGHT_CLOUDY
    ),
    FOG("fog", R.string.sky_fog, LayoutIconName.WEATHER_FOGGY, LayoutIconName.WEATHER_NIGHT_FOGGY),
    DRIZZLE(
        "drizzle",
        R.string.sky_drizzle,
        LayoutIconName.WEATHER_RAINY,
        LayoutIconName.WEATHER_NIGHT_RAINY
    ),
    RAIN(
        "rain",
        R.string.sky_rain,
        LayoutIconName.WEATHER_RAINY,
        LayoutIconName.WEATHER_NIGHT_RAINY
    ),
    SNOW("snow", R.string.sky_snow, LayoutIconName.WEATHER_SNOW, LayoutIconName.WEATHER_NIGHT_SNOW),
    THUNDERSTORM(
        "thunderstorms",
        R.string.sky_thunderstorm,
        LayoutIconName.WEATHER_THUNDERSTORM,
        LayoutIconName.WEATHER_NIGHT_THUNDERSTORM
    );

    fun icon(day: Boolean): LayoutIconName = if (day) dayIcon else nightIcon

    companion object {
        // The WMO codes Open-Meteo uses: open-meteo.com/en/docs, "WMO Weather interpretation codes".
        fun of(code: Int): Sky = when (code) {
            0, 1 -> CLEAR
            2 -> PARTLY_CLOUDY
            45, 48 -> FOG
            in 51..57 -> DRIZZLE
            in 61..67, in 80..82 -> RAIN
            in 71..77, 85, 86 -> SNOW
            in 95..99 -> THUNDERSTORM
            else -> CLOUDY
        }
    }
}
