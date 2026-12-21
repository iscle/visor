package com.macedonga.visor.data.notifications

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.provider.Telephony
import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.meta.wearable.notification.IconRequest
import com.macedonga.visor.data.proto.meta.wearable.notification.iconResponse
import com.macedonga.visor.di.DefaultDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** The glasses' svc46 icon requests (type 9): an app's icon for a notification. */
class NotifyIcons @Inject constructor(
    @ApplicationContext private val context: Context,
    @param:DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : Responder {

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.messageType != MT_ICON_REQUEST) return
        val pkg =
            runCatching { IconRequest.parseFrom(message.payload).appIdentifier }.getOrDefault("")
        val jpeg = withContext(defaultDispatcher) { render(pkg) }
        val response = iconResponse {
            appIdentifier = pkg
            success = jpeg != null
            if (jpeg != null) this.iconData = jpeg.toByteString() else errorReason =
                "unknown package"
        }
        connection.send(
            DataXConnection.mirror(message.info.channelId),
            response.toByteArray(),
            messageType = MT_ICON_RESPONSE
        )
    }

    /** The app's icon as a 78 x 78 JPEG, or null when the package has none. */
    private fun render(pkg: String): ByteArray? = runCatching {
        val pm = context.packageManager
        val d = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
            ?: installed(pkg).firstNotNullOfOrNull { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
            ?: return null
        d.iconBytes(ICON, Bitmap.CompressFormat.JPEG)
    }.getOrNull()

    // Chat notifications carry the app ids the glasses gate on, not the phone's packages.
    private fun installed(appId: String): List<String> = when (appId) {
        "com.android.sms" -> listOfNotNull(Telephony.Sms.getDefaultSmsPackage(context))
        else -> APP_PACKAGES[appId].orEmpty()
    }

    companion object {
        private val APP_PACKAGES = mapOf(
            "com.facebook.messenger" to listOf("com.facebook.orca", "com.facebook.mlite"),
            "com.whatsapp" to listOf("com.whatsapp.w4b"),
            "com.instagram" to listOf("com.instagram.android"),
        )
        private const val MT_ICON_REQUEST = 9
        private const val MT_ICON_RESPONSE = 10

        /** An icon's side in pixels, as Meta's app draws them, for svc46 answers and mirrored notifications alike. */
        const val ICON = 78
    }
}

/** [d] drawn on a [px] x [px] square, compressed as [format]. */
internal fun Drawable.iconBytes(px: Int, format: Bitmap.CompressFormat): ByteArray {
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    this.setBounds(0, 0, px, px)
    this.draw(Canvas(bmp))
    return ByteArrayOutputStream().also { bmp.compress(format, 100, it) }.toByteArray()
}
