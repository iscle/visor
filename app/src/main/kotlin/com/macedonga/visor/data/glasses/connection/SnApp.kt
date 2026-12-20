package com.macedonga.visor.data.glasses.connection

import com.macedonga.visor.data.proto.snapp.IntentData
import com.macedonga.visor.data.proto.snapp.StartPolicy
import com.macedonga.visor.data.proto.snapp.intentData
import com.macedonga.visor.data.proto.snapp.sNIntent
import com.macedonga.visor.data.proto.snapp.startApp

/** The app manager's StartApp, StopApp and SNIntent, on svc28 ([SVC_STATUS]) and svc29, and its result codes. */
object SnApp {
    const val MT_START_APP = 2000
    const val MT_START_APP_RESPONSE = 2001
    const val MT_STOP_APP = 2002
    const val MT_STOP_APP_RESPONSE = 2003
    const val MT_SNINTENT = 2300

    const val SUCCESS = 1L
    const val ALREADY_STARTED = 12L

    private val WORDS = listOf(
        "unknown", "success", "unknown message", "unhandled message", "payload corrupted", "unsupported app",
        "not enough battery", "thermal throttling", "not enough storage", "start failed", "stop failed",
        "not running", "already started", "not enough priority", "charger not connected", "denied by peak power", "power down",
    )

    /** A start answered [code]: the app runs. */
    fun started(code: Long?): Boolean = code == SUCCESS || code == ALREADY_STARTED

    fun words(code: Long): String = if (code >= 0 && code < WORDS.size) WORDS[code.toInt()] else "error $code"

    fun data(key: String, value: Boolean): IntentData = intentData { this.key = key; boolValue = value }

    fun data(key: String, value: Int): IntentData = intentData { this.key = key; intValue = value }

    fun data(key: String, value: Double): IntentData = intentData { this.key = key; doubleValue = value }

    fun data(key: String, value: String): IntentData = intentData { this.key = key; stringValue = value }

    /** StartApp or StopApp, which carry the same; [policy] is a StartPolicy. */
    fun app(id: Long, data: List<IntentData> = emptyList(), policy: ByteArray? = null): ByteArray = startApp {
        appId = id
        policy?.let { this.policy = StartPolicy.parseFrom(it) }
        this.data += data
    }.toByteArray()

    fun intent(action: String, data: List<IntentData> = emptyList()): ByteArray = sNIntent {
        this.action = action
        this.data += data
    }.toByteArray()
}
