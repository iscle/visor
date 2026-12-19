package com.macedonga.visor.domain.model.log

/** One request the glasses had the phone make: [outcome] stays null while it runs. */
data class GlassesRequest(
    val id: Long,
    val at: Long,
    val url: String,
    val source: Int,
    /** What was asked besides the link: image size and format, compression. */
    val options: String = "",
    val outcome: String? = null,
    val failed: Boolean = false,
    val bytes: Long = 0,
    val millis: Long = 0,
    /** How many times in a row the same request ended the same way. */
    val times: Int = 1,
)

/** Request log sources other than the data fetcher's, whose numbers the glasses give. */
object RequestSource {
    const val TUNNEL = -1
    const val META = -2
    const val LOCATION = -3
    const val SMS = -4
    const val CALLS = -5
    const val MAPS = -6
}
