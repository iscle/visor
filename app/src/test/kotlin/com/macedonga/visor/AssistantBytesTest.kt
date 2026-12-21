package com.macedonga.visor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.assistant.CloudSpeech
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.DefaultHearingRepository
import com.macedonga.visor.data.assistant.GlassesPhotos
import com.macedonga.visor.data.assistant.LiveAiCamera
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.data.assistant.SVC_ASSISTANT
import com.macedonga.visor.data.assistant.SpeechModels
import com.macedonga.visor.data.assistant.Voice
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpServerRepository
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.proto.meta.assistant.ActiveDeviceStateResponse
import com.macedonga.visor.data.proto.meta.assistant.MwaResourceSyncRequest
import com.macedonga.visor.data.proto.meta.assistant.mwaResourceSnapshotRequest
import com.macedonga.visor.data.proto.meta.assistant.mwaResourceSyncAck
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** svc15's plain protobuf messages against recorded.txt: the registration, the envelope's ack and a message in pieces. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AssistantBytesTest {
    @Before
    fun locale() = Locale.setDefault(Locale.US)

    /** A part of the phone these messages never touch. */
    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("${method.name} is not for this test") } as T

    private fun said(pattern: String): (ByteArray) -> Boolean = { Regex(pattern).matches(String(it)) }

    @Test
    fun `registering, an envelope, and a message over 1 KB`() = lineTest { line ->
        val app: Application = ApplicationProvider.getApplicationContext()
        val (glasses, _) = connected(line)
        val dir = Files.createTempDirectory("assistant").toFile()
        val stores = OwnDisk().stores
        val store = DefaultAssistantConfigRepository(stores)
        val diary = DefaultDiaryRepository(dir, testScopes())
        val camera = object : LiveAiCamera {
            override fun on() = Unit
            override fun off() = Unit
            override val frames = emptyFlow<Boolean>()
        }
        val assistant = DefaultAssistantRepository(
            app, glasses, Voice(app, defaultDispatcher = Dispatchers.Default), ModelConversation(store, diary, DefaultMcpRepository(app, DefaultMcpServerRepository(stores), FakeHttp.client, testScopes()), unused(), unused(), DefaultChatGptRepository(stores, store, FakeHttp.ktor, FakeHttp.client, testScopes()), unused(), FakeHttp.ktor, ioDispatcher = Dispatchers.IO),
            store, AirshipReceiver(dir), diary, liveSession = emptyFlow(), liveFrame = { null }, camera = camera, glassesPhotos = GlassesPhotos(),
            glassesVoice = { null }, liveAiDetailed = { false }, hearing = DefaultHearingRepository(glasses), processingTimeoutS = { null }, phone = unused(),
            display = { true }, cameraAction = { false }, apps = unused(), stores = stores,
            speech = CloudSpeech(FakeHttp.ktor, FakeHttp.ktorStaying), models = SpeechModels(), http = FakeHttp.client,
            scopes = testScopes(),
            defaultDispatcher = Dispatchers.Default,
        )
        val uuid = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"
        val random = arrayOf("1" to said("\\d{13}-$uuid"), "2" to said(uuid))
        val m0 = line.pinNext("assistant messages", *random, "3" to said("$uuid-m0")).channel
        line.ask(assistant, SVC_ASSISTANT, 1001, Pb.int(1, 1) + Pb.text(2, "life"), channel = m0 and 0x7FFF)
        val s0 = line.pinNext("assistant streams", *random, "3" to said("$uuid-s0")).channel
        line.ask(assistant, SVC_ASSISTANT, 5001, channel = s0 and 0x7FFF)
        for (type in listOf(11, 1031, 1038, 1016, 1029, 1039, 1032)) {
            val checks = when (type) { 11 -> arrayOf("1" to said("\\d{13}-$uuid")); 1016, 1029 -> emptyArray(); else -> arrayOf("1" to said(uuid)) }
            line.pinNext("assistant resource $type", *checks).let { assertEquals(type, it.type) }
        }
        repeat(4) { assertEquals(1010, line.next().type) }

        line.ask(assistant, SVC_ASSISTANT, 9000, Pb.int(1, 77) + Pb.int(2, 1033) + Pb.bytes(3, ByteArray(0)), channel = m0 and 0x7FFF)
        line.pinNext("assistant envelope ack")
        // Id 0 is left out of an envelope; it is acked all the same, as Meta's app does.
        line.ask(assistant, SVC_ASSISTANT, 9000, Pb.int(2, 1033) + Pb.bytes(3, ByteArray(0)), channel = m0 and 0x7FFF)
        line.next().let { assertEquals(9001, it.type); assertArrayEquals(ByteArray(0), it.payload) }

        line.ask(assistant, SVC_ASSISTANT, 1046, channel = m0 and 0x7FFF)
        line.next().let { assertEquals(1047, it.type); assertTrue(ActiveDeviceStateResponse.parseFrom(it.payload).isActive) }

        // A resource snapshot: each resource under its request id, again until the glasses acknowledge it.
        line.ask(assistant, SVC_ASSISTANT, 1049, mwaResourceSnapshotRequest { requestId = "snap" }.toByteArray(), channel = m0 and 0x7FFF)
        for (type in listOf(1032, 1039)) {
            val sent = line.next()
            assertEquals(type, sent.type)
            val sync = MwaResourceSyncRequest.parseFrom(sent.payload)
            assertEquals("snap", sync.requestId)
            assertTrue(isUuidText(sync.syncId.toByteArray()))
            val again = line.next()
            assertEquals("sent again unacknowledged", listOf(type, sync.syncId), listOf(again.type, MwaResourceSyncRequest.parseFrom(again.payload).syncId))
            line.ask(assistant, SVC_ASSISTANT, 1050, mwaResourceSyncAck { syncId = sync.syncId }.toByteArray(), channel = m0 and 0x7FFF)
        }

        val enrolling = launch { assistant.wakeWord.enroll("Hey you", listOf(ByteArray(1500) { 4 })) }
        line.pinNext("assistant pieces head", "3" to said(uuid))
        // The event inside has an id of its own, so its bytes are only put together and measured.
        val pieces = listOf(line.next(), line.next())
        val sizes = pieces.mapIndexed { i, m ->
            val f = Pb.read(m.payload); val bytes = f.getValue(1).single() as ByteArray; val id = f.getValue(2).single() as ByteArray
            assertEquals(1003, m.type)
            assertArrayEquals(Pb.bytes(1, bytes) + Pb.bytes(2, id) + Pb.int(3, i.toLong()), m.payload)
            bytes.size
        }
        assertEquals(1024, sizes[0]); assertTrue(sizes[1] in 1..1024)
        enrolling.cancel()
    }
}
