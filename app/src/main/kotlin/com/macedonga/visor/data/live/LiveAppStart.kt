package com.macedonga.visor.data.live

import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppResponse
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Starts the glasses-side app on svc28 before the stream. Its answer comes on whichever session is up, Bluetooth or Wi-Fi. */
@Singleton
class LiveAppStart @Inject constructor(private val snApp: SnApp, private val notes: LiveNotes) {
    private var answer: CompletableDeferred<Int>? = null

    /** A StartAppResponse; read only while a start waits or has waited for one. */
    fun onAnswer(payload: ByteArray) {
        answer?.complete(CompanionDeviceStartAppResponse.parseFrom(payload).errorCodeValue)
    }

    /** Asks for [app] with [send] and waits a while for the answer, going on without one. */
    suspend fun start(app: GlassesApp, send: (suspend (DataXConnection) -> Unit) -> Unit) {
        notes.say("Starting ${app.label} (app ${app.id}) on the glasses")
        val started = CompletableDeferred<Int>().also { answer = it }
        send { it.sendOnService(SVC_STATUS, SnApp.MT_START_APP, snApp.app(app.id)) }
        val code = withTimeoutOrNull(APP_START_MS) { started.await() }
        notes.say(if (code == null) "No answer from the app manager in ${APP_START_MS / 1000} s, going on" else "App manager: ${snApp.words(code)}")
    }

    private companion object {
        const val APP_START_MS = 7_000L
    }
}
