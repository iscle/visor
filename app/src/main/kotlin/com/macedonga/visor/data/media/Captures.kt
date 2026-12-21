package com.macedonga.visor.data.media

import com.macedonga.visor.data.flat.CaptureMessage
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.domain.model.media.Asset
import com.macedonga.visor.domain.model.media.Capture
import java.nio.ByteBuffer

/** svc18, media management: lists the captures and re-queues one onto airship. */
const val SVC_MEDIA = 18

private const val MT_ENUMERATE = 1
private const val MT_RETRY_REQUEST = 0x80
const val MT_CAPTURE = 6
const val MT_LIST_DONE = 2
private const val MT_DELETE = 3
const val MT_DELETE_OK = 4
const val MT_DELETE_FAIL = 5
private const val MT_ASSET_REQUEST = 0x83
const val MT_ASSET_GONE = 0x85
private const val MT_LINK_CHANGE = 0x86
const val MT_LINK_CHANGE_OK = 0x87
const val MT_CAPTURE_GONE = 0x82

/** Link type 1 is the RFCOMM link already up. The glasses accept 1, 3 and 7. */
const val LINK_BLUETOOTH = 1

/** Ask for the capture list. Each capture comes back on its own as [MT_CAPTURE]. */
suspend fun DataXConnection.enumerateCaptures() =
    request(this, MT_ENUMERATE, ByteArray(0))

/** Put a whole capture back on the airship queue for [linkType]: payload `<handle>:<linkType>`. */
suspend fun DataXConnection.requestCapture(
    handle: String,
    linkType: Int = LINK_BLUETOOTH
) =
    request(this, MT_LINK_CHANGE, "$handle:$linkType".toByteArray())

/** Send a whole capture again, as the Meta app asks when none of it came: payload `<handle>`. */
suspend fun DataXConnection.requestRedelivery(handle: String) =
    request(this, MT_RETRY_REQUEST, handle.toByteArray())

/** Queue one asset of a capture: payload `<handle>:<assetId>`. Used for previews, which ride on Bluetooth. */
suspend fun DataXConnection.requestAsset(handle: String, assetId: String) =
    request(this, MT_ASSET_REQUEST, "$handle:$assetId".toByteArray())

/**
 * Delete a capture from the glasses, as the Meta app does once it has one: payload `<handle>`. They answer
 * [MT_DELETE_OK] with the handle, or [MT_DELETE_FAIL] with `<handle>:<reason>`.
 */
suspend fun DataXConnection.deleteCapture(handle: String) =
    request(this, MT_DELETE, handle.toByteArray())

private suspend fun request(connection: DataXConnection, type: Int, payload: ByteArray) =
    connection.sendOnService(SVC_MEDIA, type, payload)

/** One [MT_CAPTURE] flatbuffer. A part that cannot be read costs only itself, as long as there is a handle. */
fun ByteArray.parseCapture(): Capture? {
    val info = readable { CaptureMessage.getRootAsCaptureMessage(ByteBuffer.wrap(this@parseCapture)).info() }
        ?: return null
    val handle = readable { info.handle() }?.takeIf { it.isNotEmpty() } ?: return null
    val count = readable { info.assetsLength() }?.takeIf { it in 0..MAX_ASSETS } ?: 0
    val assets = (0 until count).mapNotNull { i ->
        readable {
            val asset = info.assets(i)
            Asset(asset.id(), asset.kind(), asset.size())
        }?.takeIf { it.id.isNotEmpty() }
    }
    val meta = readable { info.meta() }
    return Capture(
        handle,
        readable { info.kind() } ?: 0,
        assets,
        readable { meta?.timestampNs() } ?: 0,
        landscape = readable { meta?.aspectRatio() } == 1,
        stabilization = readable { meta?.video()?.stabilization() } ?: 0,
    )
}

private const val MAX_ASSETS = 4096

// The generated readers trust the bytes: a broken offset shows as whichever exception it runs into.
private inline fun <T> readable(read: () -> T?): T? = runCatching(read).getOrNull()
