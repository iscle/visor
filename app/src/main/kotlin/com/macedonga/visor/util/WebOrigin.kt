package com.macedonga.visor.util

import android.net.Uri

/** scheme://host[:port], lower case, the port only when it is not the scheme's own: as the browser compares them. */
fun webOriginOf(url: String): String? {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()?.takeIf { it == "https" || it == "http" } ?: return null
    val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    val port = uri.port.takeIf { it >= 0 && it != if (scheme == "https") 443 else 80 }
    return "$scheme://$host" + (port?.let { ":$it" } ?: "")
}
