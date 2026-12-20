package com.macedonga.visor.domain.repository.settings

/** What the phone itself tells a screen's model, and the system pages it opens for one. */
interface ThisPhoneRepository {
    /** The Wi-Fi network the phone is on, when Android gives it. */
    fun wifiSsid(): String?

    /** Bluetooth may connect and scan: the glasses can be found. */
    fun nearbyAllowed(): Boolean

    fun openTab(url: String)
    fun click()
    fun share(text: String)
    fun dial(number: String)
    fun copy(text: String)

    val fontScale: Float
    val densityDpi: Int
    val screenReader: Boolean
    val reduceMotion: Boolean
}
