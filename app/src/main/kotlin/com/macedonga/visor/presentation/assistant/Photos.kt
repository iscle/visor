package com.macedonga.visor.presentation.assistant

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import coil3.request.allowHardware
import coil3.size.Scale
import com.macedonga.visor.presentation.gallery.Images
import com.macedonga.visor.presentation.gallery.rememberBitmap
import java.io.File

/** A diary photo with [side] pixels on its short side, in plain memory so that [averageColor] can read it. */
@Composable
fun rememberDiaryPhoto(path: String?, side: Int = 1080): State<Bitmap?> = key(path) {
    val context = LocalContext.current
    rememberBitmap(path?.let { Images.request(context, File(it), "$it:$side").size(side).scale(Scale.FILL).allowHardware(false).build() })
}

/** A picture's colour as one value, for the light to lean towards. */
fun Bitmap.averageColor(): Color {
    val px = IntArray(this.width * this.height).also { this@averageColor.getPixels(it, 0, this@averageColor.width, 0, 0, this@averageColor.width, this@averageColor.height) }
    var r = 0L
    var g = 0L
    var b = 0L
    for (p in px) {
        r += (p shr 16) and 0xFF
        g += (p shr 8) and 0xFF
        b += p and 0xFF
    }
    val n = px.size.coerceAtLeast(1)
    return Color((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
}
