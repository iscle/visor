package com.macedonga.visor.data.identity

import android.content.Context
import android.os.Build
import android.telephony.TelephonyManager
import com.macedonga.visor.data.link.PeerAppInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** The user agent the Meta app sends on every call to Meta: Android's own, and the app and the phone in brackets. */
@Singleton
class MetaUserAgent @Inject constructor(@ApplicationContext private val context: Context) {

    val value: String by lazy { format(phone()) }

    /** What the agent tells of the phone. */
    class Phone(
        val httpAgent: String,
        val locale: String,
        val carrier: String,
        val manufacturer: String,
        val brand: String,
        val model: String,
        val release: String,
        val abis: List<String>,
        val density: Float,
        val width: Int,
        val height: Int,
        val soc: String?,
    )

    private fun phone(): Phone {
        val metrics = context.resources.displayMetrics
        // The Meta app names the 32-bit ABIs when there are any, else all of them.
        val abis = Build.SUPPORTED_32_BIT_ABIS.takeIf { it.isNotEmpty() } ?: Build.SUPPORTED_ABIS
        return Phone(
            httpAgent = System.getProperty("http.agent").orEmpty(),
            locale = Locale.getDefault().toString(),
            carrier = context.getSystemService(TelephonyManager::class.java)?.networkOperatorName.orEmpty(),
            manufacturer = Build.MANUFACTURER,
            brand = Build.BRAND,
            model = Build.MODEL,
            release = Build.VERSION.RELEASE,
            abis = abis.toList(),
            density = metrics.density,
            width = metrics.widthPixels,
            height = metrics.heightPixels,
            soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else null,
        )
    }

    companion object {
        private const val APP = "StellaForAndroid"
        private const val PACKAGE = "com.facebook.stella"
        private const val BUILD = "1136988404"

        /** As the Meta app writes it; values it does not trust are escaped as a form field is. */
        fun format(phone: Phone): String = buildString {
            fun plain(key: String, value: String) = append(key).append('/').append(value).append(';')
            fun escaped(key: String, value: String) = plain(key, URLEncoder.encode(value, "UTF-8"))
            append(phone.httpAgent).append(" [")
            plain("FBAN", APP)
            escaped("FBAV", PeerAppInfo.META_APP_VERSION)
            plain("FBPN", PACKAGE)
            escaped("FBLC", phone.locale.ifEmpty { "en_US" })
            plain("FBBV", BUILD)
            escaped("FBCR", phone.carrier)
            escaped("FBMF", phone.manufacturer)
            escaped("FBBD", phone.brand)
            escaped("FBDV", phone.model)
            escaped("FBSV", phone.release)
            val abi = phone.abis.firstOrNull().orEmpty()
            val second = phone.abis.getOrNull(1).orEmpty()
            append("FBCA/").append(URLEncoder.encode(abi, "UTF-8")).append(':').append(URLEncoder.encode(second, "UTF-8")).append(';')
            append("FBDM/{density=").append(phone.density).append(",width=").append(phone.width)
                .append(",height=").append(phone.height).append("};")
            escaped("FBSN", "Android")
            phone.soc?.let { escaped("FBSOC", it) }
            append(']')
        }
    }
}
