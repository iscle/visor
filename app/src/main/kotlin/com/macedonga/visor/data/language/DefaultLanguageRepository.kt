package com.macedonga.visor.data.language

import android.content.Context
import com.macedonga.visor.R
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.assistant.SpeechModels
import com.macedonga.visor.data.assistant.Voice
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.identity.MetaGraph
import com.macedonga.visor.data.identity.number
import com.macedonga.visor.data.identity.path
import com.macedonga.visor.data.identity.text
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.data.identity.token.TokenError
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.AirshipReceiver
import com.macedonga.visor.data.media.sizeWords
import com.macedonga.visor.data.storage.PerPair
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.DefaultDispatcher
import com.macedonga.visor.domain.model.assistant.PhoneSpeech
import com.macedonga.visor.domain.model.assistant.PhoneSpeechException
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.parseBuild
import com.macedonga.visor.domain.model.settings.GLASSES_LANGUAGES
import com.macedonga.visor.domain.model.settings.GlassesLanguage
import com.macedonga.visor.domain.model.settings.GlassesVoice
import com.macedonga.visor.domain.model.settings.LanguageError
import com.macedonga.visor.domain.model.settings.LanguageWork
import com.macedonga.visor.domain.model.settings.PackOffer
import com.macedonga.visor.domain.model.settings.VOICE_KEY
import com.macedonga.visor.domain.model.settings.isPhoneVoice
import com.macedonga.visor.domain.model.settings.languageOfVoice
import com.macedonga.visor.domain.repository.settings.LanguageRepository
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.util.sizeWords
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Language packs for the glasses: Meta's zip for a language, fetched with the user's login, sent to the glasses
 * over Wi-Fi Direct on airship `language_resource`, then the assistant voice switched to it. The glasses unpack
 * it themselves.
 */
@Singleton
class DefaultLanguageRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val login: DefaultLoginRepository,
    private val connection: DefaultGlassesRepository,
    private val settings: DefaultGlassesSettingsRepository,
    private val live: DefaultLiveRepository,
    private val airship: AirshipReceiver,
    stores: Stores,
    private val log: DefaultEventLogRepository,
    private val download: PackDownload,
    private val graph: MetaGraph,
    private val models: SpeechModels,
    scopes: CoroutineScopes,
    @param:DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : LanguageRepository {
    private val scope = scopes.io("LanguageInstaller")

    // Installed on the glasses: each pair has its own.
    @Volatile
    private var wearing = connection.pairSerial.value
    private val saved = PerPair(stores, "languages", emptySet(), SetSerializer(String.serializer()))
    private val dir = File(context.filesDir, "packs")

    private val _work = MutableStateFlow<LanguageWork>(LanguageWork.Idle)
    override val work: StateFlow<LanguageWork> = _work.asStateFlow()

    /** The languages on the glasses, as far as this phone knows: the built-in one, those installed from here, the one in use. */
    private val _installed = MutableStateFlow(saved[wearing] + "en_US")
    override val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    init {
        scope.launch {
            connection.pairSerial.filterNotNull().distinctUntilChanged().collect { serial ->
                if (serial == wearing) return@collect
                wearing = serial
                _installed.value = saved[serial] + "en_US"
            }
        }
    }

    /** What Meta has, by pack suffix, and why it could not be asked. */
    private val _offers = MutableStateFlow<Map<String, PackOffer>>(emptyMap())
    override val offers: StateFlow<Map<String, PackOffer>> = _offers.asStateFlow()
    private val _offersProblem = MutableStateFlow("")
    override val offersProblem: StateFlow<String> = _offersProblem.asStateFlow()

    private var job: Job? = null

    init {
        // The voice in use says its language is there.
        scope.launch {
            settings.state.collect {
                settings.value(VOICE_KEY).languageOfVoice()?.takeUnless { it.partner }
                    ?.let { markInstalled(it.locale) }
            }
        }
    }

    override fun refreshOffers() {
        scope.launch {
            runSuspendCatching { ask(GLASSES_LANGUAGES.mapNotNull { it.pack }) }
                .onSuccess { found ->
                    _offers.value = found.associateBy { it.feature.removePrefix(LANGUAGE_FEATURE) }
                    _offersProblem.value = ""
                }
                .onFailure { _offersProblem.value = it.message.orEmpty() }
        }
    }

    override fun install(language: GlassesLanguage) {
        val pack = language.pack ?: return
        if (job?.isActive == true) return
        launchWork(language) {
            step(language, LanguageWork.Step.ASKING)
            val offer = ask(listOf(pack)).firstOrNull() ?: throw LanguageError(
                "Meta has no pack of this language for these glasses",
                R.string.language_err_no_pack
            )
            dir.mkdirs()
            // Named by version: a zip left by a failed send is not sent for a newer one, and older ones go.
            val zip = File(dir, "${offer.resource}-${offer.version}.zip")
            dir.listFiles { f ->
                (f.name.startsWith(offer.resource + "-") || f.name.startsWith(offer.resource + ".zip")) && !f.name.startsWith(
                    zip.name
                )
            }
                ?.forEach { it.delete() }
            if (!zip.exists()) {
                log.add("Language: downloading ${offer.resource} ${offer.version}, ${offer.size.sizeWords()}")
                download.fetch(offer, zip, SPARE_BYTES) { done ->
                    _work.value = LanguageWork.Working(
                        language,
                        LanguageWork.Step.DOWNLOADING,
                        done,
                        offer.size
                    )
                }
            }
            if (connection.state.value.link != LinkState.READY) throw LanguageError(
                "the glasses are not connected",
                R.string.language_err_offline
            )
            step(language, LanguageWork.Step.SENDING, 0, zip.length())
            log.add("Language: sending ${zip.name} to the glasses over Wi-Fi")
            // The name as the Meta app sends it: it-language_resource becomes it_language_resource.zip.
            val why = live.overWifi { mux ->
                airship.send(
                    mux,
                    NAMESPACE,
                    offer.resource.replace('-', '_') + ".zip",
                    zip
                ) { done ->
                    _work.value = LanguageWork.Working(
                        language,
                        LanguageWork.Step.SENDING,
                        done,
                        zip.length()
                    )
                }.why
            }
            if (why != null) throw LanguageError(why, R.string.language_err_wifi)
            markInstalled(language.locale)
            zip.delete()
            step(language, LanguageWork.Step.SWITCHING)
            switchVoice(language.defaultVoice)
            log.add("Language: ${language.locale} is on the glasses")
            _work.value = LanguageWork.Finished(language)
        }
    }

    /** Runs [block] as the one job: cancelled, the card goes; failed, it says why. */
    private fun launchWork(language: GlassesLanguage, block: suspend () -> Unit) {
        job = scope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                _work.value = LanguageWork.Idle
                throw error
            } catch (error: Exception) {
                log.add("Language: ${language.locale} failed: ${error.message}")
                val step = (_work.value as? LanguageWork.Working)?.step
                val offline = error is IOException || (error as? TokenError)?.unreachable == true
                val known: LanguageError? = when {
                    error is LanguageError -> error
                    error is NoSpace -> LanguageError(
                        error.message.orEmpty(),
                        R.string.language_err_space,
                        context.sizeWords(error.bytes)
                    )

                    step == LanguageWork.Step.SENDING -> LanguageError(
                        error.message.orEmpty(),
                        R.string.language_err_wifi
                    )

                    offline && (step == LanguageWork.Step.ASKING || step == LanguageWork.Step.DOWNLOADING) -> LanguageError(
                        error.message.orEmpty(),
                        R.string.language_err_network
                    )

                    else -> null
                }
                _work.value = LanguageWork.Failed(
                    language,
                    known?.words,
                    known?.args?.toList().orEmpty(),
                    error.message.orEmpty()
                )
            }
        }
    }

    override fun cancel() {
        job?.cancel()
    }

    override fun dismiss() {
        if (job?.isActive != true) _work.value = LanguageWork.Idle
    }

    override fun use(voice: GlassesVoice) {
        if (job?.isActive == true) return
        val language = voice.id.languageOfVoice() ?: return
        // A voice on the glasses: its row shows the switch and a refusal, as the glasses report them.
        if (!language.partner) {
            settings.write(VOICE_KEY, voice.id)
            return
        }
        launchWork(language) {
            if (connection.state.value.link != LinkState.READY) throw LanguageError(
                "the glasses are not connected",
                R.string.language_err_offline
            )
            val locale = language.javaLocale
            step(language, LanguageWork.Step.CHECKING_PHONE)
            val recognitionChecked = checkPhone(voice.id)
            step(language, LanguageWork.Step.SWITCHING)
            switchVoice(voice.id)
            models.prepare(context, locale) { log.add("Language: $it") }
            _work.value = LanguageWork.Finished(language, recognitionChecked)
        }
    }

    internal suspend fun checkPhone(voiceId: String): Boolean {
        if (!voiceId.isPhoneVoice()) return true
        val language = voiceId.languageOfVoice() ?: error("unknown phone voice: $voiceId")
        val locale = language.javaLocale
        val voice = Voice(context, defaultDispatcher = defaultDispatcher)
        return try {
            val recognitionChecked = models.supports(context, locale)
            voice.checkLanguage(locale)
            recognitionChecked
        } catch (e: PhoneSpeechException) {
            throw LanguageError(
                e.message.orEmpty(), when (e.problem) {
                    PhoneSpeech.OLD_ANDROID -> R.string.language_err_old_android
                    PhoneSpeech.NO_RECOGNITION -> R.string.language_err_no_recognition
                    PhoneSpeech.NO_RECOGNITION_FOR_LANGUAGE -> R.string.language_err_no_recognition_for
                    PhoneSpeech.NO_VOICE -> R.string.language_err_no_voice
                }
            )
        } finally {
            voice.close()
        }
    }

    internal suspend fun switchVoice(voiceId: String) {
        if (!settings.write(
                VOICE_KEY,
                voiceId
            )
        ) throw LanguageError(
            "the voice could not be sent to the glasses",
            R.string.language_err_send
        )
        val defaultVoice = settings.catalogue[VOICE_KEY]?.default
        val confirmed = withTimeoutOrNull(20_000) {
            settings.state.first { state ->
                VOICE_KEY !in state.pending && (state.stored[VOICE_KEY] ?: defaultVoice) == voiceId
            }
        }
        if (confirmed == null) {
            throw if (VOICE_KEY in settings.state.value.kept) LanguageError(
                "the glasses kept their previous voice",
                R.string.language_err_kept
            )
            else LanguageError(
                "the glasses did not confirm the voice",
                R.string.language_err_unconfirmed
            )
        }
    }

    private fun step(
        language: GlassesLanguage,
        step: LanguageWork.Step,
        done: Long = 0,
        total: Long = 0
    ) {
        _work.value = LanguageWork.Working(language, step, done, total)
    }

    private fun markInstalled(locale: String) {
        if (locale in _installed.value) return
        _installed.update { it + locale }
        saved.update(wearing) { _installed.value - "en_US" }
    }

    private suspend fun ask(packs: List<String>): List<PackOffer> =
        offersFor(packs.map { LANGUAGE_FEATURE + it })

    /** What Meta has for these glasses under the constellation [features], named in full. */
    suspend fun offersFor(features: List<String>): List<PackOffer> {
        val info = connection.state.value.buildInfo
            ?: error("connect the glasses once, so they say which they are")
        val build = info.build.parseBuild()?.takeIf { it.firmware.isNotEmpty() }
            ?: error("the glasses' build is unknown")
        return login.source.withToken { token ->
            packOffers(
                token,
                info.serial,
                build.firmware,
                features,
                build.otaType
            )
        }
    }

    private companion object {
        const val FETCH_UPDATES_DOC = "10649732309712548951633872342"
        const val NAMESPACE = "language_resource"
        const val SPARE_BYTES = 50_000_000L
    }

    /**
     * FetchConstellationFeatureUpdates, the Meta app's own query: what Meta has for [features] on the glasses
     * with [serial] running [firmware]. [token] is the AR token from the login.
     */
    private suspend fun packOffers(
        token: Token,
        serial: String,
        firmware: String,
        features: List<String>,
        deviceType: String,
    ): List<PackOffer> {
        val info = buildJsonObject {
            put("device_type", deviceType)
            put("device_serial", serial)
            put("device_firmware_version", firmware)
            put("device_feature_list", buildJsonArray {
                for (f in features) add(buildJsonObject {
                    put("feature_name", f)
                    put("feature_version", JsonNull)
                })
            })
            put("device_artifact_list", JsonArray(emptyList()))
            // The rest as the Meta app sends them: a session of its own, no constellation device, manifest v1.
            put("device_ota_session_id", UUID.randomUUID().toString())
            put("device_firmware_full_update_only", false)
            put("device_firmware_rollout_token", JsonNull)
            put("device_manage_mode", JsonNull)
            put("constellation_device_type", JsonNull)
            put("constellation_device_firmware_version", JsonNull)
            put("constellation_device_serial", JsonNull)
            put("supports_firmware_manifest_v1", true)
        }
        val (status, json) = graph.constellation(token, "FetchConstellationFeatureUpdates", FETCH_UPDATES_DOC, info)
        val responses = json.path("data", "xar_constellation_feature_updates")?.get("constellation_updates_response_info") as? JsonArray
            ?: throw TokenError("Meta answered $status without updates")
        return responses.mapNotNull { it as? JsonObject }.flatMap { r ->
            (r["resource_updates_info"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.flatMap { u ->
                val feature = u.path("feature")?.text("feature_name").orEmpty()
                (u["feature_resource_updates_info"] as? JsonArray).orEmpty().mapNotNull { e ->
                    val o = e as? JsonObject ?: return@mapNotNull null
                    PackOffer(
                        feature = feature,
                        resource = o.text("resource_name") ?: return@mapNotNull null,
                        version = o.text("resource_version").orEmpty(),
                        url = o.text("file_uri") ?: return@mapNotNull null,
                        size = o.number("file_size") ?: 0,
                        sha256 = o.text("file_checksum").orEmpty(),
                        appId = o.text("app_id").orEmpty(),
                        type = o.text("resource_type").orEmpty(),
                    )
                }
            }
        }
    }
}
