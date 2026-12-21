package com.macedonga.visor.data.display

import android.content.Context
import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.firmware.Ota
import com.macedonga.visor.data.glasses.protocol.SVC_OTA
import com.macedonga.visor.data.glasses.protocol.toBytes
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.language.DefaultLanguageRepository
import com.macedonga.visor.data.language.NoSpace
import com.macedonga.visor.data.language.PackDownload
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.proto.oculus.ota.OTAFeature
import com.macedonga.visor.data.proto.oculus.ota.OtaUpdateInstallError
import com.macedonga.visor.data.proto.oculus.ota.OtaUpdateResourceVerifyStatus
import com.macedonga.visor.data.proto.oculus.ota.additionalPackage
import com.macedonga.visor.data.proto.oculus.ota.oTAFeature
import com.macedonga.visor.data.proto.oculus.ota.otaFeatureChangeRequests
import com.macedonga.visor.data.proto.oculus.ota.otaUpdateInstall
import com.macedonga.visor.data.proto.oculus.ota.otaUpdateInstallKey
import com.macedonga.visor.data.storage.PerPair
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.display.PackFailure
import com.macedonga.visor.domain.model.display.PackPhase
import com.macedonga.visor.domain.model.display.PackWork
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.settings.PackOffer
import com.macedonga.visor.domain.repository.display.CaptionPackRepository
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer

private class PackException(val trouble: PackFailure, message: String) : Exception(message)

/** Installs Meta's captions and translation packs over svc29 and remembers which this phone installed. */
@Singleton
class DefaultCaptionPackRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val languages: DefaultLanguageRepository,
    private val connection: DefaultGlassesRepository,
    private val live: DefaultLiveRepository,
    private val airship: AirshipReceiver,
    stores: Stores,
    private val log: DefaultEventLogRepository,
    private val download: PackDownload,
    scopes: CoroutineScopes,
    private val ota: Ota,
) : CaptionPackRepository {
    private val scope = scopes.io("CaptionPacks")

    @Volatile
    private var wearing = connection.pairSerial.value
    private val saved =
        PerPair(stores, "caption_packs", emptySet(), SetSerializer(String.serializer()))
    private val dir = File(context.filesDir, "caption_packs")

    private val _installed = MutableStateFlow(saved[wearing])
    override val installed: StateFlow<Set<String>> = _installed.asStateFlow()
    private val _offers = MutableStateFlow<Map<String, PackOffer>>(emptyMap())
    override val offers: StateFlow<Map<String, PackOffer>> = _offers.asStateFlow()
    private val _work = MutableStateFlow<PackWork>(PackWork.Idle)
    override val work: StateFlow<PackWork> = _work.asStateFlow()
    private var job: Job? = null

    init {
        scope.launch {
            connection.pairSerial.filterNotNull().distinctUntilChanged().collect { serial ->
                if (serial == wearing) return@collect
                wearing = serial
                _installed.value = saved[serial]
                _offers.value = emptyMap()
            }
        }
    }

    override fun look(feature: String) {
        if (feature in _offers.value) return
        scope.launch {
            runSuspendCatching { languages.offersFor(listOf(FEATURE + feature)) }.getOrNull()
                ?.firstOrNull()
                ?.let { offer -> _offers.update { it + (feature to offer) } }
        }
    }

    override fun install(feature: String) {
        if (job?.isActive == true) return
        job = scope.launch {
            // What any other failure is: the download until the pack is on the phone, then the glasses.
            var stage = PackFailure.DOWNLOAD
            try {
                if (connection.state.value.link != LinkState.READY) throw PackException(
                    PackFailure.GLASSES,
                    "the glasses are not connected"
                )
                _work.value = PackWork.Working(feature, PackPhase.DOWNLOADING)
                val offer = _offers.value[feature] ?: languages.offersFor(listOf(FEATURE + feature))
                    .firstOrNull()
                ?: throw PackException(PackFailure.NO_PACK, "Meta has no pack for these glasses")
                dir.mkdirs()
                // Only this pack is kept, so a retry still resumes it.
                val keep = setOf(offer.resource + ".zip", offer.resource + ".zip.part")
                dir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
                val zip = File(dir, offer.resource + ".zip")
                if (!zip.exists()) {
                    log.add("Captions: downloading ${offer.resource} ${offer.version}")
                    download.fetch(offer, zip, SPARE_BYTES) {
                        _work.value =
                            PackWork.Working(feature, PackPhase.DOWNLOADING, it, offer.size)
                    }
                }
                stage = PackFailure.GLASSES
                if (connection.state.value.link != LinkState.READY) throw PackException(
                    PackFailure.GLASSES,
                    "the glasses are not connected"
                )
                log.add("Captions: installing ${zip.name} on the glasses over Wi-Fi")
                val why = live.overWifi { mux ->
                    try {
                        installOn(mux, feature, offer, zip)
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        e.message ?: e::class.java.simpleName
                    }
                }
                if (why != null) error(why)
                zip.delete()
                _installed.update { it + feature }
                saved.update(wearing) { _installed.value }
                log.add("Captions: ${offer.resource} is on the glasses")
                _work.value = PackWork.Idle
            } catch (error: CancellationException) {
                _work.value = PackWork.Idle
                throw error
            } catch (error: Throwable) {
                log.add("Captions: $feature failed: ${error.message}")
                _work.value = when (error) {
                    is NoSpace -> PackWork.Failed(feature, PackFailure.NO_SPACE, error.bytes)
                    is PackException -> PackWork.Failed(feature, error.trouble)
                    else -> PackWork.Failed(feature, stage)
                }
            }
        }
    }

    override fun cancel() {
        job?.cancel()
    }

    private suspend fun installOn(
        mux: DataXConnection,
        feature: String,
        offer: PackOffer,
        zip: File
    ) = coroutineScope {
        val fromGlasses = Channel<ServiceData>(Channel.UNLIMITED)
        val listening = launch(start = CoroutineStart.UNDISPATCHED) {
            live.wifiData.collect {
                if (it.serviceId == SVC_OTA) fromGlasses.send(it)
            }
        }

        suspend fun next(type: Int, ms: Long): ServiceData? = withTimeoutOrNull(ms) {
            var m: ServiceData
            do {
                m = fromGlasses.receive()
                if (m.messageType == Ota.MT_ERROR) error(
                    "the glasses stopped the install: ${
                        errorWords(
                            m.payload
                        )
                    }"
                )
                if (m.messageType == MT_RESOURCE_VERIFY) verified(m.payload)?.let { error(it) }
            } while (m.messageType != type)
            m
        }
        try {
            val artifact = UUID.randomUUID()
            val raw = artifact.toBytes()
            val session = UUID.randomUUID().toString()

            // The OTA app first: its workflow waits for the install request once started.
            val megabytes = (offer.size / 1_000_000 + 1) * 2
            mux.sendOnService(
                SVC_OTA,
                SnApp.MT_START_APP,
                ota.start("resource", artifact.toString(), megabytes, autoTransfer = true)
            )
            val started = next(SnApp.MT_START_APP_RESPONSE, ANSWER_MS)
                ?: error("the glasses' OTA service did not answer")
            ota.checkStarted(started)

            val request =
                installRequest(UUID.randomUUID().toString(), session, artifact, offer, zip.length())
            mux.sendOnService(SVC_OTA, Ota.MT_INSTALL, request)
            // They ask for the file once their receiver is ready for it; earlier it is dropped.
            next(Ota.MT_FILE_STATUS, ANSWER_MS) ?: error("the glasses did not ask for the file")

            _work.value = PackWork.Working(feature, PackPhase.SENDING, 0, zip.length())
            airship.send(mux, NAMESPACE, "$artifact.zip", zip, uuid = raw) {
                _work.value = PackWork.Working(feature, PackPhase.SENDING, it, zip.length())
            }.why?.let { error(it) }

            _work.value = PackWork.Working(feature, PackPhase.INSTALLING)
            next(Ota.MT_INSTALL_COMPLETE, INSTALL_MS)
                ?: error("the glasses did not finish installing it")

            mux.sendOnService(SVC_OTA, MT_FEATURE_CHANGE, featureChange(session, offer.feature))
            val changed = next(MT_FEATURE_CHANGE_RESPONSE, ANSWER_MS)
            log.add("Captions: feature change answered " + (changed?.let { featureWords(it.payload) } ?: "nothing"))
        } finally {
            listening.cancel()
        }
    }

    companion object {
        private const val FEATURE = "com.meta.constellation.feature.air."
        private const val NAMESPACE = "ota"
        private const val SPARE_BYTES = 50_000_000L
        private const val MT_FEATURE_CHANGE = 8
        private const val MT_FEATURE_CHANGE_RESPONSE = 9
        private const val MT_RESOURCE_VERIFY = 13

        // RESOURCE_PACK, as the Meta app numbers the package it installs.
        private const val APP_RESOURCE = 1
        private const val ENABLE = 1
        private const val ANSWER_MS = 15_000L
        private const val INSTALL_MS = 240_000L

        internal fun installRequest(
            id: String,
            session: String,
            artifact: UUID,
            offer: PackOffer,
            size: Long
        ): ByteArray = otaUpdateInstall {
            key = otaUpdateInstallKey {
                this.updateVersionSessionId = id
                installSessionId = session
                attemptId = artifact.toString()
            }
            fileUuid = artifact.toBytes().toByteString()
            this.payloadSize = size
            additionalPacks += additionalPackage {
                forAppValue = APP_RESOURCE
                packageUuid = artifact.toBytes().toByteString()
                version = offer.version
                artifactId = offer.appId
                feature = offer.feature
                filename = "$artifact.zip"
            }
            resourceArtifactsOnly = true
        }.toByteArray()

        internal fun featureChange(session: String, feature: String): ByteArray =
            otaFeatureChangeRequests {
                key = otaUpdateInstallKey { installSessionId = session }
                features += oTAFeature {
                    appIdValue = APP_RESOURCE
                    this.feature = feature
                    featureStatusRequest = ENABLE
                }
            }.toByteArray()

        /** The type 9 answer, an OTAFeature as Meta's app reads it. What update_result's values mean is not known. */
        internal fun featureWords(payload: ByteArray): String = runCatching {
            val answer = OTAFeature.parseFrom(payload)
            "${answer.feature.ifEmpty { "no feature" }}, update result ${answer.updateResult}"
        }.getOrDefault(payload.toHexString())

        /** Type 13: null when the glasses verified the pack, else why not. */
        internal fun verified(payload: ByteArray): String? {
            val status = runCatching { OtaUpdateResourceVerifyStatus.parseFrom(payload) }.getOrNull()
                ?: return null
            if (status.status == OtaUpdateResourceVerifyStatus.Status.SUCCESS) return null
            return "the glasses could not verify ${status.feature.ifEmpty { status.artifactId }}: ${status.errorMessage.ifEmpty { "no reason given" }}"
        }

        internal fun errorWords(payload: ByteArray): String = runCatching {
            val error = OtaUpdateInstallError.parseFrom(payload)
            "code ${error.errorCode}" + if (error.hasError()) ", ${error.error.name}" else ""
        }.getOrDefault(payload.toHexString())
    }
}
