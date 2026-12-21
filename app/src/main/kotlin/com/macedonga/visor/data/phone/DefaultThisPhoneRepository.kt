package com.macedonga.visor.data.phone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.browser.customtabs.CustomTabsIntent
import com.macedonga.visor.domain.repository.settings.ThisPhoneRepository
import com.macedonga.visor.util.allows
import com.macedonga.visor.util.copyText
import com.macedonga.visor.util.phoneWifiSsid
import com.macedonga.visor.util.shareText
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** [ThisPhoneRepository] on Android: the context stays here, out of the ViewModels. */
@Singleton
class DefaultThisPhoneRepository @Inject constructor(@ApplicationContext private val context: Context) :
    ThisPhoneRepository {
    override fun wifiSsid(): String? = context.phoneWifiSsid()

    override fun nearbyAllowed(): Boolean =
        context.allows(Manifest.permission.BLUETOOTH_CONNECT) && context.allows(Manifest.permission.BLUETOOTH_SCAN)

    override fun openTab(url: String) {
        runCatching {
            val tab = CustomTabsIntent.Builder().build()
            tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            tab.launchUrl(context, Uri.parse(url))
        }
    }

    override fun click() {
        runCatching {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator?.vibrate(
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            )
        }
    }

    override fun share(text: String) {
        runCatching { context.shareText(text) }
    }

    override fun dial(number: String) {
        runCatching {
            context.startActivity(
                Intent(
                    Intent.ACTION_DIAL,
                    Uri.parse("tel:$number")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    override fun copy(text: String) = context.copyText(text)

    override val fontScale: Float get() = context.resources.configuration.fontScale
    override val densityDpi: Int get() = context.resources.displayMetrics.densityDpi
    override val screenReader: Boolean
        get() = context.getSystemService(AccessibilityManager::class.java)
            ?.let { it.isEnabled && it.isTouchExplorationEnabled } == true
    override val reduceMotion: Boolean
        get() = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
}
