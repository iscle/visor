package com.macedonga.visor.data.glasses.connection

import com.macedonga.visor.data.proto.meta.peerbuildinfo.DeviceInfo as PeerDeviceInfo
import com.macedonga.visor.domain.model.glasses.DeviceInfo

private fun uuidShaped(text: String): Boolean =
    text.length == 36 && text.split("-").map { it.length } == listOf(8, 4, 4, 4, 12)

/** Decode a svc100/3 DeviceInfo push. */
fun decodePeerDeviceInfo(payload: ByteArray): DeviceInfo {
    val info = PeerDeviceInfo.parseFrom(payload)
    return DeviceInfo(
        build = info.socBuildNumber,
        serial = info.deviceSerial,
        deviceUuid = if (uuidShaped(info.deviceUuid)) info.deviceUuid else "",
        model = info.externalCodeName,
        wearablesRelease = info.wearablesReleaseVersion,
        btcAddress = info.btcAddress,
    )
}
