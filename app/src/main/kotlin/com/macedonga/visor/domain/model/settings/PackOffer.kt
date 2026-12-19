package com.macedonga.visor.domain.model.settings

/** A language pack Meta has for these glasses: the zip, its size and its SHA-256. */
data class PackOffer(
    /** The constellation feature, e.g. `com.meta.constellation.feature.air.language_it_it`. */
    val feature: String,
    /** e.g. `it-language_resource`. */
    val resource: String,
    val version: String,
    val url: String,
    val size: Long,
    val sha256: String,
    /** What the glasses' OTA install names it by, e.g. `7506485332707669`. */
    val appId: String = "",
    /** e.g. `RESOURCE_PACK`. */
    val type: String = "",
)
