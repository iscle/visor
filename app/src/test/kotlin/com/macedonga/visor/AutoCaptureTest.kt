package com.macedonga.visor

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.media.DefaultAutoCaptureRepository
import com.macedonga.visor.data.proto.oculus.autocapture.AutoCaptureSessionControlFromDevice
import com.macedonga.visor.data.proto.oculus.autocapture.AutoCaptureSessionControlFromMWA
import com.macedonga.visor.data.proto.oculus.autocapture.autoCaptureSessionControlFromDevice
import com.macedonga.visor.data.proto.oculus.autocapture.autoCaptureSessionMetadata
import com.macedonga.visor.data.proto.oculus.autocapture.autoCaptureSessionStateResponse
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceErrorCode
import com.macedonga.visor.data.proto.oculus.snappmanager.SNIntent
import com.macedonga.visor.data.proto.oculus.snappmanager.SNIntentResp
import com.macedonga.visor.data.proto.oculus.snappmanager.sNIntentResp
import com.macedonga.visor.domain.model.media.AutoCapture
import com.macedonga.visor.domain.model.media.AutoCaptureMode
import com.macedonga.visor.domain.model.media.AutoCaptureProblem
import com.macedonga.visor.domain.model.media.AutoCaptureRequest
import com.macedonga.visor.domain.model.media.AutoCaptureState
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

/** Autocapture: the app manager's intent and its answer on svc28, and the sessions the glasses offer on svc1998. */
class AutoCaptureTest {
    private suspend fun until(what: String, ok: () -> Boolean) {
        withTimeoutOrNull(5_000) { while (!ok()) delay(10) }
        assertTrue(what, ok())
    }

    @Test fun `the phone starts and pauses autocapture as Meta's app does, and the glasses' no is shown`() = lineTest { line ->
        val (glasses, session) = connected(line)
        val capture = DefaultAutoCaptureRepository(glasses, testScopes(), snApp = SnApp())
        capture.start(AutoCaptureMode.WORKOUT)
        val sent = line.nextFor(28)
        assertEquals(2300, sent.type)
        val intent = SNIntent.parseFrom(sent.payload)
        assertEquals("action.autocapture.start", intent.action.toStringUtf8())
        assertEquals(listOf("trigger" to "mwa_request", "sessionMode" to "workout"), intent.dataList.map { it.key.toStringUtf8() to it.s.toStringUtf8() })
        assertTrue(capture.state.value.busy)
        session.say(28, 2301, sNIntentResp { code = SNIntentResp.SNIntentStatus.SUCCESS }.toByteArray())
        until("on") { !capture.state.value.busy }
        assertEquals(AutoCaptureState(AutoCapture.On(AutoCaptureMode.WORKOUT), AutoCaptureRequest.Idle), capture.state.value)

        capture.pause(true)
        assertEquals("action.autocapture.pause", SNIntent.parseFrom(line.nextFor(28).payload).action.toStringUtf8())
        session.say(28, 2301, sNIntentResp {
            code = SNIntentResp.SNIntentStatus.FAILURE
            failureReason = SNIntentResp.FailureReason.newBuilder().setErrorCode(CompanionDeviceErrorCode.forNumber(6)).build()
        }.toByteArray())
        until("refused") { capture.state.value.request is AutoCaptureRequest.Failed }
        assertEquals(
            AutoCaptureState(AutoCapture.On(AutoCaptureMode.WORKOUT), AutoCaptureRequest.Failed(AutoCaptureProblem.Refused("not enough battery"))),
            capture.state.value,
        )
    }

    @Test fun `on svc1998 the phone asks the glasses' state and turns down the sessions it would run`() = lineTest { line ->
        val (glasses, _) = connected(line)
        val capture = DefaultAutoCaptureRepository(glasses, testScopes(), snApp = SnApp())
        line.ask(capture, DefaultAutoCaptureRepository.SVC, 4)
        val query = line.next()
        assertEquals(5, query.type)
        assertEquals(AutoCaptureSessionControlFromMWA.SessionState.AUTO_CAPTURE_SESSION_MWA_STATE_QUERY, AutoCaptureSessionControlFromMWA.parseFrom(query.payload).sessionState)

        line.ask(capture, DefaultAutoCaptureRepository.SVC, 7, autoCaptureSessionStateResponse { overallState = AutoCaptureSessionControlFromDevice.SessionState.AUTO_CAPTURE_SESSION_DEVICE_STATE_STARTED }.toByteArray())
        assertEquals(AutoCapture.On(null), capture.state.value.session)

        line.ask(capture, DefaultAutoCaptureRepository.SVC, 4, autoCaptureSessionControlFromDevice {
            sessionState = AutoCaptureSessionControlFromDevice.SessionState.AUTO_CAPTURE_SESSION_DEVICE_STATE_START
            experience = AutoCaptureSessionControlFromDevice.Experience.AUTO_CAPTURE_SESSION_EXPERIENCE_ACTIVITY
            metadata = autoCaptureSessionMetadata { sessionId = "w1" }
        }.toByteArray())
        val no = AutoCaptureSessionControlFromMWA.parseFrom(line.next().payload)
        assertEquals(AutoCaptureSessionControlFromMWA.Result.AUTO_CAPTURE_SESSION_CONTROL_RESULT_ERROR_SMART_WATCH_UNAVAILABLE, no.result)
        assertEquals(listOf(AutoCaptureSessionControlFromDevice.Experience.AUTO_CAPTURE_SESSION_EXPERIENCE_ACTIVITY, "w1"), listOf(no.experience, no.metadata.sessionId))

        line.ask(capture, DefaultAutoCaptureRepository.SVC, 4, autoCaptureSessionControlFromDevice { sessionState = AutoCaptureSessionControlFromDevice.SessionState.AUTO_CAPTURE_SESSION_DEVICE_STATE_STOPPED }.toByteArray())
        assertEquals(AutoCapture.Off, capture.state.value.session)
    }

    @Test fun `with no link the ask fails at once`() {
        FakeKeystore.install()
        val pairs = DefaultOwnedPairsRepository(Files.createTempDirectory("pair").toFile(), KeystoreSealer(), Dispatchers.IO)
        val glasses = DefaultGlassesRepository(pairs, { _, _ -> throw IllegalStateException("no link in this test") }, ioDispatcher = Dispatchers.IO)
        val capture = DefaultAutoCaptureRepository(glasses, testScopes(), snApp = SnApp())
        capture.start(AutoCaptureMode.LIFESTYLE)
        assertEquals(AutoCaptureState(AutoCapture.Off, AutoCaptureRequest.Failed(AutoCaptureProblem.NotConnected)), capture.state.value)
    }
}
