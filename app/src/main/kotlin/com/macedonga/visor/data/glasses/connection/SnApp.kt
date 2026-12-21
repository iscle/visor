package com.macedonga.visor.data.glasses.connection

import javax.inject.Inject
import com.google.protobuf.kotlin.toByteStringUtf8
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartApp.CompanionDeviceAppLaunchPolicy
import com.macedonga.visor.data.proto.oculus.snappmanager.SNIntentData
import com.macedonga.visor.data.proto.oculus.snappmanager.companionDeviceStartApp
import com.macedonga.visor.data.proto.oculus.snappmanager.companionDeviceStopApp
import com.macedonga.visor.data.proto.oculus.snappmanager.sNIntent
import com.macedonga.visor.data.proto.oculus.snappmanager.sNIntentData

/** The app manager's StartApp, StopApp and SNIntent, on svc28 ([SVC_STATUS]) and svc29, and its result codes. */
class SnApp @Inject constructor() {
    companion object {
        const val MT_START_APP = 2000
        const val MT_START_APP_RESPONSE = 2001
        const val MT_STOP_APP = 2002
        const val MT_STOP_APP_RESPONSE = 2003
        const val MT_SNINTENT = 2300

        const val SUCCESS = 1
        const val ALREADY_STARTED = 12

        private val WORDS = listOf(
            "unknown", "success", "unknown message", "unhandled message", "payload corrupted", "unsupported app",
            "not enough battery", "thermal throttling", "not enough storage", "start failed", "stop failed",
            "not running", "already started", "not enough priority", "charger not connected", "denied by peak power", "power down",
        )
    }

    /** A start answered [code]: the app runs. */
    fun started(code: Int?): Boolean = code == SUCCESS || code == ALREADY_STARTED

    fun words(code: Int): String = WORDS.getOrElse(code) { "error $code" }

    fun data(key: String, value: Boolean): SNIntentData = sNIntentData { this.key = key.toByteStringUtf8(); b = value }

    fun data(key: String, value: Int): SNIntentData = sNIntentData { this.key = key.toByteStringUtf8(); i = value }

    fun data(key: String, value: Double): SNIntentData = sNIntentData { this.key = key.toByteStringUtf8(); d = value }

    fun data(key: String, value: String): SNIntentData = sNIntentData { this.key = key.toByteStringUtf8(); s = value.toByteStringUtf8() }

    /** StartApp. */
    fun app(id: Int, data: List<SNIntentData> = emptyList(), policy: CompanionDeviceAppLaunchPolicy? = null): ByteArray = companionDeviceStartApp {
        appIDValue = id
        policy?.let { this.policy = it }
        this.data += data
    }.toByteArray()

    /** StopApp, whose data is another field than StartApp's. */
    fun stop(id: Int, data: List<SNIntentData> = emptyList()): ByteArray = companionDeviceStopApp {
        appIDValue = id
        this.data += data
    }.toByteArray()

    fun intent(action: String, data: List<SNIntentData> = emptyList()): ByteArray = sNIntent {
        this.action = action.toByteStringUtf8()
        this.data += data
    }.toByteArray()
}
