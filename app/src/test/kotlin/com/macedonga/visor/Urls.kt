package com.macedonga.visor

import java.io.IOException
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.util.function.Function

/**
 * Where java.net.URL goes in the tests: to [open], and nowhere without one. The JVM takes one URL factory for its whole
 * life and Robolectric may load this class more than once, so what is open sits in the system properties.
 */
object Urls {
    private const val SLOT = "visor.test.web"

    fun open(connect: (URL) -> URLConnection) {
        System.getProperties()[SLOT] = Function<URL, URLConnection> { connect(it) }
        // Refused when this class's copy in an earlier sandbox set it: that one reads the same slot.
        runCatching {
            URL.setURLStreamHandlerFactory { scheme ->
                if (scheme != "http" && scheme != "https") null else object : URLStreamHandler() {
                    override fun getDefaultPort() = if (scheme == "http") 80 else 443

                    @Suppress("UNCHECKED_CAST")
                    override fun openConnection(u: URL): URLConnection =
                        (System.getProperties()[SLOT] as? Function<URL, URLConnection>)?.apply(u) ?: throw IOException("no web in tests")
                }
            }
        }
    }

    fun close() {
        System.getProperties().remove(SLOT)
    }
}
