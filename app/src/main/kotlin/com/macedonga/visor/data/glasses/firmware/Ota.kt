package com.macedonga.visor.data.glasses.firmware

import javax.inject.Inject
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceAppID
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppKt.CompanionDeviceAppLaunchPolicyKt.requiredStorage
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppKt.companionDeviceAppLaunchPolicy
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppResponse

/** svc29's OTA app, as resource packs start it, and its message types. Visor never installs firmware. */
class Ota @Inject constructor(private val snApp: SnApp) {
    companion object {
        const val MT_INSTALL = 1
        const val MT_PROGRESS = 2
        const val MT_ERROR = 3
        const val MT_FILE_STATUS = 4
        const val MT_INSTALL_COMPLETE = 7
        // The OTA app's id in svc29 starts.
        const val APP = CompanionDeviceAppID.OTA_VALUE
    }

    /** StartApp for the OTA app, asking the glasses for [megabytes] of room. */
    fun start(otaType: String, attemptId: String, megabytes: Long, autoTransfer: Boolean): ByteArray {
        val data = listOf(snApp.data("ota_type", otaType), snApp.data("attempt_id", attemptId))
        return snApp.app(
            APP,
            if (autoTransfer) data + snApp.data("app_transfer_auto", true) else data,
            policy = companionDeviceAppLaunchPolicy { requiredSpace = requiredStorage { this.requiredSpaceMB = megabytes } },
        )
    }

    /** Throws unless the start's [answer] says the app runs; already started, its workflow still takes the request. */
    fun checkStarted(answer: ServiceData) {
        val code = runCatching { CompanionDeviceStartAppResponse.parseFrom(answer.payload).errorCodeValue }.getOrDefault(0)
        if (!snApp.started(code)) error("the glasses would not start an install (code $code)")
    }
}
