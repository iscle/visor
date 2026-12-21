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
) {
    // Request log sources other than the data fetcher's, whose numbers the glasses give.
    companion object {
        const val FROM_TUNNEL = -1
        const val FROM_META = -2
        const val FROM_LOCATION = -3
        const val FROM_SMS = -4
        const val FROM_CALLS = -5
        const val FROM_MAPS = -6
    }
}

