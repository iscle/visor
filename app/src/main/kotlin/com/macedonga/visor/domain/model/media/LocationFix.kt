package com.macedonga.visor.domain.model.media

/** Where the phone was when the glasses took something: wall-clock time, degrees, metres of accuracy. */
data class LocationFix(val at: Long, val lat: Double, val lng: Double, val accuracyM: Float)
