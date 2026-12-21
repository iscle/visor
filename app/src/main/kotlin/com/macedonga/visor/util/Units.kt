package com.macedonga.visor.util

import android.content.Context
import android.text.format.Formatter
import androidx.core.text.util.LocalePreferences
import androidx.core.text.util.LocalePreferences.TemperatureUnit

/** [bytes] in the phone's language: "14 MB", "1.2 GB". */
fun Context.sizeWords(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)

/** [celsius] in the phone's temperature unit: its regional preference, else what its region uses. */
fun Double.temperatureWords(decimals: Int = 0): String {
    val pattern = "%.${decimals}f"
    return when (LocalePreferences.getTemperatureUnit()) {
        TemperatureUnit.FAHRENHEIT -> pattern.format(this * 9 / 5 + 32) + "°F"
        TemperatureUnit.KELVIN -> pattern.format(this + 273.15) + " K"
        else -> pattern.format(this) + "°C"
    }
}
