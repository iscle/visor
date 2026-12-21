package com.macedonga.visor.presentation.settings

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.assistant.ANSWER_WAITS
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.CHATGPT_USAGE
import com.macedonga.visor.domain.model.assistant.ChatGptFailure
import com.macedonga.visor.domain.model.assistant.ChatGptSignIn
import com.macedonga.visor.domain.model.assistant.ModelInfo
import com.macedonga.visor.domain.model.assistant.ModelRefused
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.Refusal
import com.macedonga.visor.domain.model.assistant.SPEECH_LANGUAGES
import com.macedonga.visor.domain.model.assistant.TtsPath
import com.macedonga.visor.domain.model.assistant.isLiveModelId
import com.macedonga.visor.domain.model.settings.Topic
import com.macedonga.visor.domain.model.settings.VOICE_KEY
import com.macedonga.visor.domain.model.settings.isPhoneVoice
import com.macedonga.visor.domain.model.settings.ownName
import com.macedonga.visor.domain.util.runSuspendCatching
import com.macedonga.visor.presentation.common.VisorIcons
import com.macedonga.visor.presentation.common.openAppPage
import com.macedonga.visor.presentation.components.ActionPill
import com.macedonga.visor.presentation.components.ChoiceSheet
import com.macedonga.visor.presentation.components.KeyLine
import com.macedonga.visor.presentation.components.NavRow
import com.macedonga.visor.presentation.components.PillsRow
import com.macedonga.visor.presentation.components.RowFrame
import com.macedonga.visor.presentation.components.Rows
import com.macedonga.visor.presentation.components.SIDE
import com.macedonga.visor.presentation.components.SearchField
import com.macedonga.visor.presentation.components.SectionLabel
import com.macedonga.visor.presentation.components.SheetAnswers
import com.macedonga.visor.presentation.components.SheetBody
import com.macedonga.visor.presentation.components.SheetTitle
import com.macedonga.visor.presentation.components.Spinner
import com.macedonga.visor.presentation.components.TextSheet
import com.macedonga.visor.presentation.components.ValueRow
import com.macedonga.visor.presentation.components.VisorSheet
import com.macedonga.visor.presentation.components.isWebAddress
import com.macedonga.visor.presentation.components.masked
import com.macedonga.visor.presentation.components.rememberOnResume
import com.macedonga.visor.presentation.components.row
import com.macedonga.visor.presentation.features.featureSection
import com.macedonga.visor.presentation.navigation.IntegrationsKey
import com.macedonga.visor.presentation.navigation.MemoriesKey
import com.macedonga.visor.presentation.navigation.WakeWordKey
import com.macedonga.visor.presentation.settings.components.GlassesRow
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.settings.components.VisorToggleRow
import com.macedonga.visor.presentation.settings.components.words
import com.macedonga.visor.presentation.theme.Visor
import com.macedonga.visor.util.localNetworkAllowed
import com.macedonga.visor.util.paste
import com.macedonga.visor.util.reachesLocalNetwork
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a refusal means, in the app's words, and the button that fixes it, when there is one. */
private class Fix(val words: String, val action: String?, val run: () -> Unit)

/**
 * Meta AI: whether Visor answers "Hey Meta", with which provider, key and model (listed live from the provider,
 * which also proves the key), how it answers, and the glasses' own assistant settings under them.
 */
@Composable
fun AssistantSettingsScreen(open: (NavKey) -> Unit, model: AssistantSettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val ui by model.state.collectAsStateWithLifecycle()
    val voice = ui.settings.stored[VOICE_KEY] ?: model.value(VOICE_KEY)
    val partner = voice.isPhoneVoice()
    val activity = LocalActivity.current
    var hearing by rememberOnResume { Need.MIC.granted(context) }
    // Refused for good, the next tap on Allow opens Visor's own page, not the answer itself.
    var hearingRefused by rememberSaveable { mutableStateOf(false) }
    val askHearing = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hearing = granted
        hearingRefused = !granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
    }
    // Android 17 blocks home-network addresses without the local network permission (#184).
    var lanAllowed by rememberOnResume { context.localNetworkAllowed() }
    var lanRefused by rememberSaveable { mutableStateOf(false) }
    val askLan = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        lanAllowed = granted
        lanRefused = !granted && Build.VERSION.SDK_INT >= 37 && activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK) == false
    }
    val lanUrls = listOfNotNull(
        ui.config.baseUrl.takeIf { ui.config.provider == Provider.OPENAI_COMPATIBLE },
        ui.config.liveBaseUrl.takeIf { ui.config.liveProvider == Provider.OPENAI_COMPATIBLE && !ui.config.liveSameProvider },
        ui.config.phraseBaseUrl.takeIf { it.isNotBlank() },
        ui.config.ttsBaseUrl.takeIf { ui.config.tts == TtsPath.CLOUD },
    )
    val needsLan by produceState(false, lanAllowed, lanUrls) { value = !lanAllowed && lanUrls.any { it.reachesLocalNetwork() } }

    var check by remember { mutableStateOf<KeyCheck>(KeyCheck.None) }
    LaunchedEffect(ui.config.provider, ui.config.apiKey, ui.config.baseUrl, ui.config.chatGpt, lanAllowed) {
        if (!ui.config.hasModel) {
            check = KeyCheck.None
            return@LaunchedEffect
        }
        check = KeyCheck.Checking
        delay(350)
        check = model.check(ui.config, explain = true, withPlan = true)
    }

    // Listing the speech service's models checks its key and fills the model list.
    var ttsCheck by remember { mutableStateOf<KeyCheck>(KeyCheck.None) }
    LaunchedEffect(ui.config.tts, ui.config.ttsBaseUrl, ui.config.ttsApiKey, lanAllowed) {
        if (ui.config.tts != TtsPath.CLOUD || ui.config.ttsApiKey.isBlank()) {
            ttsCheck = KeyCheck.None
            return@LaunchedEffect
        }
        ttsCheck = KeyCheck.Checking
        delay(350)
        val probe = ui.config.copy(provider = Provider.OPENAI_COMPATIBLE, baseUrl = ui.config.ttsBaseUrl, apiKey = ui.config.ttsApiKey)
        ttsCheck = model.check(probe)
    }

    // Listing the wake phrase server's models checks its address and key and fills its model list.
    var phraseCheck by remember { mutableStateOf<KeyCheck>(KeyCheck.None) }
    LaunchedEffect(ui.config.phraseBaseUrl, ui.config.phraseApiKey, lanAllowed) {
        val probe = ui.config.phraseConfig
        if (probe == null) {
            phraseCheck = KeyCheck.None
            return@LaunchedEffect
        }
        phraseCheck = KeyCheck.Checking
        delay(350)
        phraseCheck = model.check(probe)
    }

    var liveCheck by remember { mutableStateOf<KeyCheck>(KeyCheck.None) }
    LaunchedEffect(ui.config.liveProvider, ui.config.liveSameProvider, ui.config.liveApiKey, ui.config.liveBaseUrl, lanAllowed) {
        val p = ui.config.liveProvider
        if (p == null || ui.config.liveSameProvider || (p != Provider.OPENAI_COMPATIBLE && ui.config.liveApiKey.isBlank()) ||
            (p == Provider.OPENAI_COMPATIBLE && ui.config.liveBaseUrl.isBlank())
        ) {
            liveCheck = KeyCheck.None
            return@LaunchedEffect
        }
        liveCheck = KeyCheck.Checking
        delay(350)
        val probe = ui.config.copy(provider = p, apiKey = ui.config.liveApiKey, baseUrl = ui.config.liveBaseUrl)
        liveCheck = model.check(probe, explain = true)
    }

    var sheet by remember { mutableStateOf<String?>(null) }

    // Sign in with ChatGPT: the page opens once; back in Visor the plan's first use is said once.
    var opened by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(ui.signIn) {
        val s = ui.signIn
        if (s is ChatGptSignIn.Waiting && s.url != opened) {
            opened = s.url
            model.pageOpened(s.url)
            context.openInBrowser(s.url)
        }
    }
    // Back from the browser without signing in: the row stops waiting.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        model.leftBrowser()
    }
    val plan = ui.config.provider == Provider.CHATGPT
    LaunchedEffect(plan, ui.config.chatGpt, ui.noteShown) {
        if (plan && ui.config.chatGpt.isNotEmpty() && !ui.noteShown) sheet = "plan_note"
    }

    var trial by rememberSaveable { mutableStateOf("") }
    var trialError by remember { mutableStateOf<Throwable?>(null) }
    var trying by remember { mutableStateOf(false) }
    var ttsTrying by remember { mutableStateOf(false) }
    var ttsProblem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val phoneSpeaks = voice.phoneSpeaksVoice(ui.sessionVoices) || ui.config.speechLanguage.isNotEmpty()
    val known = model.specs.keys

    SettingsPage(stringResource(R.string.topic_meta_ai)) {
        item(key = "main") {
            Rows(
                { VisorToggleRow(model.toggle("assistant")!!, sub = ui.phase.words()) },
                if (!hearing) row {
                    RowFrame(stringResource(R.string.access_mic), onClick = null) {
                        ActionPill(stringResource(R.string.allow), { if (hearingRefused) context.openAppPage() else askHearing.launch(Manifest.permission.RECORD_AUDIO) }, modifier = Modifier.padding(start = 12.dp))
                    }
                } else null,
                if (needsLan) row {
                    RowFrame(stringResource(R.string.mcp_local_network), onClick = null) {
                        ActionPill(stringResource(R.string.allow), { if (lanRefused) context.openAppPage() else if (Build.VERSION.SDK_INT >= 37) askLan.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }, modifier = Modifier.padding(start = 12.dp))
                    }
                } else null,
            )
        }
        item(key = "model") {
            Column {
                SectionLabel(stringResource(R.string.ai_section_model))
                Rows(
                    { ValueRow(stringResource(R.string.ai_provider), providerName(ui.config.provider), onClick = { sheet = "provider" }) },
                    if (ui.config.provider == Provider.OPENAI_COMPATIBLE) row {
                        ValueRow(stringResource(R.string.ai_base_url), ui.config.baseUrl, onClick = { sheet = "url" })
                    } else null,
                    if (plan) row {
                        ChatGptRow(ui.config.chatGpt, ui.signIn, ui.limited, ui.notShared, check, onStart = model::startSignIn, onOpen = { sheet = "chatgpt" })
                    } else row {
                        val (sub, problem) = keyWords(check)
                        val why = (check as? KeyCheck.Refused)?.why ?: (check as? KeyCheck.Failed)?.why
                        val fix = why?.let { fixFor(it, ui.config.provider) { sheet = "model" } }
                        RowFrame(
                            stringResource(R.string.ai_key),
                            onClick = { sheet = "key" },
                            value = ui.config.apiKey.masked() ?: stringResource(R.string.settings_not_set),
                            sub = sub, problem = fix?.words ?: problem, busy = check == KeyCheck.Checking,
                            below = fix?.action?.let { label -> { ActionPill(label, fix.run, Modifier.padding(top = 8.dp), quiet = true) } },
                        ) {
                            Icon(VisorIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = Visor.colors.textTertiary)
                        }
                    },
                    {
                        ValueRow(
                            stringResource(R.string.ai_model),
                            ui.config.answerModel.modelWords().ifEmpty { stringResource(R.string.settings_not_set) },
                            onClick = { sheet = "model" },
                        )
                    },
                    {
                        ValueRow(
                            stringResource(R.string.ai_lines_model),
                            if (ui.config.linesModel.isBlank()) stringResource(R.string.ai_same_model) else ui.config.linesModel.modelWords(),
                            onClick = { sheet = "lines" },
                        )
                    },
                    {
                        // Tests the key and the model: the answer, or why there is none, comes under the row.
                        val ready = check !is KeyCheck.Refused && ui.config.hasModel
                        val prompt = stringResource(R.string.ai_try_prompt)
                        val fix = (trialError as? ModelRefused)?.why?.let { fixFor(it, ui.config.provider) { sheet = "model" } }
                        RowFrame(
                            stringResource(R.string.ai_try),
                            dim = !ready,
                            onClick = if (ready && !trying) ({
                                trial = ""
                                trialError = null
                                trying = true
                                scope.launch {
                                    runSuspendCatching { model.ask(prompt) }
                                        .onSuccess { trial = it }
                                        .onFailure { trialError = it }
                                    trying = false
                                }
                            }) else null,
                            sub = trial.ifEmpty { null },
                            problem = fix?.words ?: trialError?.let { stringResource(R.string.ai_try_failed, it.message.orEmpty()) },
                            below = fix?.action?.let { label -> { ActionPill(label, fix.run, Modifier.padding(top = 8.dp), quiet = true) } },
                            busy = trying,
                        )
                    },
                )
            }
        }
        item(key = "live_ai") {
            val liveProvider = ui.config.liveProvider
            Column {
                SectionLabel(stringResource(R.string.meta_ai_live_ai))
                Rows(
                    {
                        ValueRow(
                            stringResource(R.string.ai_provider),
                            liveProvider?.let { providerName(it) } ?: stringResource(R.string.ai_same_model),
                            sub = if (liveProvider == null) stringResource(R.string.ai_live_same_sub) else null,
                            onClick = { sheet = "live_provider" },
                        )
                    },
                    if (liveProvider == Provider.OPENAI_COMPATIBLE && !ui.config.liveSameProvider) row {
                        ValueRow(stringResource(R.string.ai_base_url), ui.config.liveBaseUrl, onClick = { sheet = "live_url" })
                    } else null,
                    if (liveProvider != null && !ui.config.liveSameProvider) row {
                        val (sub, problem) = keyWords(liveCheck)
                        val why = (liveCheck as? KeyCheck.Refused)?.why ?: (liveCheck as? KeyCheck.Failed)?.why
                        val fix = why?.let { fixFor(it, liveProvider) { sheet = "live_model" } }
                        RowFrame(
                            stringResource(R.string.ai_key),
                            onClick = { sheet = "live_key" },
                            value = ui.config.liveApiKey.masked() ?: stringResource(R.string.settings_not_set),
                            sub = sub, problem = fix?.words ?: problem, busy = liveCheck == KeyCheck.Checking,
                            below = fix?.action?.let { label -> { ActionPill(label, fix.run, Modifier.padding(top = 8.dp), quiet = true) } },
                        ) {
                            Icon(VisorIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = Visor.colors.textTertiary)
                        }
                    } else null,
                    if (liveProvider != null) row {
                        ValueRow(
                            stringResource(R.string.ai_model),
                            ui.config.effectiveLiveModel.removePrefix("models/").modelWords().ifEmpty { stringResource(R.string.settings_not_set) },
                            onClick = { sheet = "live_model" },
                        )
                    } else null,
                    if (liveProvider != null) row {
                        ValueRow(
                            stringResource(R.string.ai_tts_voice),
                            ui.config.liveVoice.ifEmpty {
                                liveProvider.liveDefaultVoice.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.ai_default_model, it) }
                                    ?: stringResource(R.string.ai_tts_voice_default)
                            },
                            onClick = { sheet = "live_voice" },
                        )
                    } else null,
                )
            }
        }
        item(key = "wake_phrase") {
            Column {
                SectionLabel(stringResource(R.string.ai_section_phrase))
                Rows(
                    row {
                        ValueRow(
                            stringResource(R.string.ai_phrase_url),
                            ui.config.phraseBaseUrl.ifEmpty { stringResource(R.string.ai_same_model) },
                            sub = stringResource(R.string.ai_phrase_url_sub),
                            onClick = { sheet = "phrase_url" },
                        )
                    },
                    if (ui.config.phraseBaseUrl.isNotBlank()) row {
                        val (sub, problem) = when (val c = phraseCheck) {
                            KeyCheck.None -> null to null
                            KeyCheck.Checking -> stringResource(R.string.ai_key_checking) to null
                            is KeyCheck.Works -> pluralStringResource(R.plurals.ai_key_works, c.models.size, c.models.size) to null
                            is KeyCheck.Refused -> null to stringResource(R.string.ai_key_refused, c.words)
                            is KeyCheck.Failed -> null to stringResource(R.string.ai_key_failed, c.words)
                        }
                        ValueRow(
                            stringResource(R.string.ai_phrase_key),
                            ui.config.phraseApiKey.masked() ?: stringResource(R.string.settings_not_set),
                            onClick = { sheet = "phrase_key" }, sub = sub, problem = problem, busy = phraseCheck == KeyCheck.Checking,
                        )
                    } else null,
                    if (ui.config.phraseBaseUrl.isNotBlank()) row {
                        ValueRow(
                            stringResource(R.string.ai_model),
                            ui.config.phraseModel.modelWords().ifEmpty { stringResource(R.string.settings_not_set) },
                            onClick = { sheet = "phrase_model" },
                        )
                    } else null,
                )
            }
        }
        item(key = "behaviour") {
            Column {
                SectionLabel(stringResource(R.string.ai_section_answers))
                Rows(
                    if (!partner) row {
                        ValueRow(
                            stringResource(R.string.ai_speech_language),
                            ui.config.speechLanguage.takeIf { it.isNotEmpty() }?.let(::languageName) ?: stringResource(R.string.ai_speech_language_glasses),
                            onClick = { sheet = "speech" },
                        )
                    } else null,
                    {
                        // When the glasses can't speak a turn, their own voice is no choice; the cloud still is.
                        PillsRow(
                            stringResource(R.string.ai_voice),
                            listOf(
                                TtsPath.GLASSES to stringResource(R.string.ai_voice_glasses),
                                TtsPath.PHONE to stringResource(R.string.ai_voice_phone),
                                TtsPath.CLOUD to stringResource(R.string.ai_tts_cloud),
                            ).filter { (path, _) -> !phoneSpeaks || path != TtsPath.GLASSES },
                            if (phoneSpeaks && ui.config.tts == TtsPath.GLASSES) TtsPath.PHONE else ui.config.tts,
                            onPick = { path -> model.update { it.copy(tts = path) } },
                        )
                    },
                    if (ui.config.tts == TtsPath.CLOUD) row {
                        ValueRow(stringResource(R.string.ai_tts_url), ui.config.ttsBaseUrl, onClick = { sheet = "tts_url" })
                    } else null,
                    if (ui.config.tts == TtsPath.CLOUD) row {
                        val (sub, problem) = when (val c = ttsCheck) {
                            KeyCheck.None -> null to null
                            KeyCheck.Checking -> stringResource(R.string.ai_key_checking) to null
                            is KeyCheck.Works -> pluralStringResource(R.plurals.ai_key_works, c.models.size, c.models.size) to null
                            is KeyCheck.Refused -> null to stringResource(R.string.ai_key_refused, c.words)
                            is KeyCheck.Failed -> null to stringResource(R.string.ai_key_failed, c.words)
                        }
                        ValueRow(
                            stringResource(R.string.ai_tts_key),
                            ui.config.ttsApiKey.masked() ?: stringResource(R.string.settings_not_set),
                            onClick = { sheet = "tts_key" }, sub = sub, problem = problem, busy = ttsCheck == KeyCheck.Checking,
                        )
                    } else null,
                    if (ui.config.tts == TtsPath.CLOUD) row {
                        ValueRow(
                            stringResource(R.string.ai_tts_model),
                            ui.config.ttsModel.modelWords().ifEmpty { stringResource(R.string.settings_not_set) },
                            onClick = { sheet = "tts_model" },
                        )
                    } else null,
                    if (ui.config.tts == TtsPath.CLOUD) row {
                        ValueRow(
                            stringResource(R.string.ai_tts_voice),
                            ui.config.ttsVoice.ifEmpty { stringResource(R.string.ai_tts_voice_default) },
                            onClick = { sheet = "tts_voice" },
                        )
                    } else null,
                    if (ui.config.tts == TtsPath.CLOUD) row {
                        // A sample sentence on the phone's speaker: no model and no glasses.
                        val sample = stringResource(R.string.ai_tts_sample)
                        RowFrame(
                            stringResource(R.string.ai_tts_try),
                            onClick = if (!ttsTrying) ({
                                ttsProblem = null
                                ttsTrying = true
                                scope.launch {
                                    try {
                                        model.preview(ui.config, sample)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        ttsProblem = e.message ?: e.javaClass.simpleName
                                    } finally {
                                        ttsTrying = false
                                    }
                                }
                            }) else null,
                            sub = if (ttsTrying) stringResource(R.string.ai_tts_trying) else null,
                            problem = ttsProblem,
                            busy = ttsTrying,
                        )
                    } else null,
                    if (ui.config.provider.audio) row {
                        val refused = ui.config.audioInput && "${ui.config.provider.name} ${ui.config.answerModel}" in ui.noAudio
                        VisorToggleRow(model.toggle("audio_input")!!, problem = if (refused) stringResource(R.string.ai_audio_unavailable) else null)
                    } else null,
                    { VisorToggleRow(model.toggle("vision")!!) },
                    if (ui.config.vision) row { VisorToggleRow(model.toggle("always_photo")!!) } else null,
                    if (partner || ui.config.voicePhotos) row { VisorToggleRow(model.toggle("voice_photos")!!) } else null,
                    if (ui.config.provider.search != null) row {
                        val refused = ui.config.webSearch && "${ui.config.provider.name} ${ui.config.answerModel}" in ui.noSearch
                        VisorToggleRow(model.toggle("web")!!, problem = if (refused) stringResource(R.string.ai_web_unavailable) else null)
                    } else null,
                    { VisorToggleRow(model.toggle("quiet_actions")!!) },
                    { VisorToggleRow(model.toggle("confirm_on_display")!!) },
                    { VisorToggleRow(model.toggle("cards_on_display")!!) },
                    {
                        PillsRow(
                            stringResource(R.string.ai_memory_window),
                            listOf(5, 10, 20, 30).map { it to stringResource(R.string.ai_minutes, it) },
                            ui.config.memoryMinutes,
                            onPick = { m -> model.update { it.copy(memoryMinutes = m) } },
                        )
                    },
                    {
                        PillsRow(
                            stringResource(R.string.ai_answer_wait),
                            ANSWER_WAITS.map { it to stringResource(R.string.ai_seconds, it) },
                            ui.config.answerWaitSeconds,
                            onPick = { s -> model.update { it.copy(answerWaitSeconds = s) } },
                        )
                    },
                    {
                        ValueRow(
                            stringResource(R.string.ai_instructions),
                            ui.config.instructions.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: stringResource(R.string.ai_instructions_none),
                            onClick = { sheet = "instructions" },
                        )
                    },
                )
            }
        }
        item(key = "places") {
            Column(Modifier.padding(top = 28.dp)) {
                Rows(
                    { NavRow(VisorIcons.Plug, stringResource(R.string.mcp_title), integrationsSummary(), onClick = { open(IntegrationsKey) }, onCard = true) },
                    { NavRow(VisorIcons.Memory, stringResource(R.string.meta_ai_memories), null, onClick = { open(MemoriesKey) }, onCard = true) },
                    { WakeWordRow(onClick = { open(WakeWordKey) }) },
                )
            }
        }
        item(key = "glasses") {
            Column {
                SectionLabel(stringResource(R.string.section_on_glasses))
                Rows(*Topic.META_AI.keys.filter { it in known }.map { key -> @Composable { GlassesRow(key) } }.toTypedArray())
            }
        }
        featureSection(Topic.META_AI, open)
    }

    when (sheet) {
        "provider" -> ChoiceSheet(
            stringResource(R.string.ai_provider),
            Provider.entries.map { Triple(it, providerName(it), providerDetail(it)) },
            ui.config.provider,
            onPick = model::switchProvider,
            onDismiss = { sheet = null },
        )
        "key" -> TextSheet(
            providerName(ui.config.provider) + " · " + stringResource(R.string.ai_key), ui.config.apiKey,
            onSave = { key -> model.update { it.copy(apiKey = key.trim()) } },
            onDismiss = { sheet = null }, secret = true, keyboard = KeyboardType.Password,
            sub = ui.config.provider.keys.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.ai_key_where, Uri.parse(it).host.orEmpty()) },
            extra = { set ->
                ActionPill(stringResource(R.string.ai_paste), { context.paste()?.let { set(it.trim()) } }, quiet = true)
                if (ui.config.provider.keys.isNotEmpty()) {
                    ActionPill(stringResource(R.string.ai_get_key), { context.openInBrowser(ui.config.provider.keys) }, quiet = true)
                }
            },
        )
        "chatgpt" -> VisorSheet({ sheet = null }) {
            SheetBody {
                SheetTitle(
                    when {
                        ui.limited -> stringResource(R.string.ai_chatgpt_limit)
                        ui.notShared -> stringResource(R.string.ai_chatgpt_not_shared)
                        else -> ui.config.chatGpt
                    },
                    stringResource(
                        when {
                            ui.limited -> R.string.ai_chatgpt_limit_text
                            ui.notShared -> R.string.ai_chatgpt_not_eligible
                            else -> R.string.ai_chatgpt_using
                        },
                    ),
                )
            }
            SheetAnswers(
                stringResource(R.string.ai_chatgpt_manage), { context.openInBrowser(CHATGPT_USAGE) },
                stringResource(R.string.mcp_sign_out), {
                    sheet = null
                    model.signOut()
                },
            )
        }
        "plan_note" -> VisorSheet({ model.noteSeen(); sheet = null }) {
            SheetBody { SheetTitle(stringResource(R.string.ai_chatgpt_plan_title), stringResource(R.string.ai_chatgpt_plan_text)) }
            SheetAnswers(
                stringResource(R.string.ai_chatgpt_got_it), { model.noteSeen(); sheet = null },
                stringResource(R.string.ai_chatgpt_manage), { context.openInBrowser(CHATGPT_USAGE) },
            )
        }
        "url" -> TextSheet(
            stringResource(R.string.ai_base_url), ui.config.baseUrl, onSave = { url -> model.update { it.copy(baseUrl = url.trim()) } },
            onDismiss = { sheet = null }, keyboard = KeyboardType.Uri, valid = String::isWebAddress,
        )
        "instructions" -> TextSheet(
            stringResource(R.string.ai_instructions), ui.config.instructions, onSave = { text -> model.update { it.copy(instructions = text) } },
            onDismiss = { sheet = null }, singleLine = false,
        )
        "speech" -> ChoiceSheet(
            stringResource(R.string.ai_speech_language),
            listOf(Triple("", stringResource(R.string.ai_speech_language_glasses), null)) + SPEECH_LANGUAGES.map { Triple(it, languageName(it), null) },
            ui.config.speechLanguage,
            onPick = { tag -> model.update { it.copy(speechLanguage = tag) } },
            onDismiss = { sheet = null },
        )
        "tts_url" -> TextSheet(
            stringResource(R.string.ai_tts_url), ui.config.ttsBaseUrl, onSave = { url -> model.update { it.copy(ttsBaseUrl = url.trim()) } },
            onDismiss = { sheet = null }, keyboard = KeyboardType.Uri, valid = String::isWebAddress,
        )
        "tts_key" -> TextSheet(
            stringResource(R.string.ai_tts_key), ui.config.ttsApiKey, onSave = { key -> model.update { it.copy(ttsApiKey = key.trim()) } },
            onDismiss = { sheet = null }, secret = true, keyboard = KeyboardType.Password,
            extra = { set -> ActionPill(stringResource(R.string.ai_paste), { context.paste()?.let { set(it.trim()) } }, quiet = true) },
        )
        "phrase_url" -> TextSheet(
            stringResource(R.string.ai_phrase_url), ui.config.phraseBaseUrl,
            onSave = { url -> model.update { it.copy(phraseBaseUrl = url.trim()) } },
            onDismiss = { sheet = null }, keyboard = KeyboardType.Uri, valid = { it.isBlank() || it.isWebAddress() },
        )
        "phrase_key" -> TextSheet(
            stringResource(R.string.ai_phrase_key), ui.config.phraseApiKey, onSave = { key -> model.update { it.copy(phraseApiKey = key.trim()) } },
            onDismiss = { sheet = null }, secret = true, keyboard = KeyboardType.Password,
            extra = { set -> ActionPill(stringResource(R.string.ai_paste), { context.paste()?.let { set(it.trim()) } }, quiet = true) },
        )
        "phrase_model" -> ModelSheet(
            title = stringResource(R.string.ai_model),
            check = phraseCheck,
            current = ui.config.phraseModel,
            emptyLabel = null,
            onPick = { id -> model.update { it.copy(phraseModel = id) } },
            onDismiss = { sheet = null },
        )
        "tts_model" -> ModelSheet(
            title = stringResource(R.string.ai_tts_model),
            check = ttsCheck,
            current = ui.config.ttsModel,
            emptyLabel = null,
            onPick = { id -> model.update { it.copy(ttsModel = id) } },
            onDismiss = { sheet = null },
        )
        "tts_voice" -> VoiceSheet(
            model::voices, ui.config.ttsBaseUrl, ui.config.ttsApiKey, ui.config.ttsModel, ui.config.ttsVoice,
            onPick = { name -> model.update { it.copy(ttsVoice = name) } }, onDismiss = { sheet = null },
        )
        "model", "lines" -> {
            val lines = sheet == "lines"
            ModelSheet(
                title = stringResource(if (lines) R.string.ai_lines_model else R.string.ai_model),
                check = check,
                current = if (lines) ui.config.linesModel else ui.config.model,
                emptyLabel = if (lines) stringResource(R.string.ai_same_model)
                    else ui.config.provider.defaultModel.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.ai_default_model, it.modelWords()) },
                onPick = { id -> model.update { if (lines) it.copy(linesModel = id) else it.copy(model = id) } },
                onDismiss = { sheet = null },
            )
        }
        "live_provider" -> ChoiceSheet<Provider?>(
            stringResource(R.string.meta_ai_live_ai) + " · " + stringResource(R.string.ai_provider),
            listOf(Triple<Provider?, String, String?>(null, stringResource(R.string.ai_same_model), stringResource(R.string.ai_live_same_sub))) +
                Provider.liveProviders.map { p ->
                    val detail = if (p == Provider.OPENAI_COMPATIBLE) stringResource(R.string.ai_openai_compatible) else stringResource(R.string.ai_live_audio_sub)
                    Triple(p as Provider?, providerName(p), detail)
                },
            ui.config.liveProvider,
            onPick = model::switchLiveProvider,
            onDismiss = { sheet = null },
        )
        "live_url" -> TextSheet(
            stringResource(R.string.meta_ai_live_ai) + " · " + stringResource(R.string.ai_base_url),
            ui.config.liveBaseUrl,
            onSave = { url -> model.update { it.copy(liveBaseUrl = url.trim()) } },
            onDismiss = { sheet = null }, keyboard = KeyboardType.Uri, valid = String::isWebAddress,
        )
        "live_key" -> {
            val liveProvider = ui.config.liveProvider
            if (liveProvider != null) {
                TextSheet(
                    providerName(liveProvider) + " · " + stringResource(R.string.ai_key), ui.config.liveApiKey,
                    onSave = { key -> model.update { it.copy(liveApiKey = key.trim()) } },
                    onDismiss = { sheet = null }, secret = true, keyboard = KeyboardType.Password,
                    sub = liveProvider.keys.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.ai_key_where, Uri.parse(it).host.orEmpty()) },
                    extra = { set ->
                        ActionPill(stringResource(R.string.ai_paste), { context.paste()?.let { set(it.trim()) } }, quiet = true)
                        if (liveProvider.keys.isNotEmpty()) {
                            ActionPill(stringResource(R.string.ai_get_key), { context.openInBrowser(liveProvider.keys) }, quiet = true)
                        }
                    },
                )
            }
        }
        "live_model" -> {
            val liveProvider = ui.config.liveProvider
            if (liveProvider != null) {
                ModelSheet(
                    title = stringResource(R.string.meta_ai_live_ai) + " · " + stringResource(R.string.ai_model),
                    check = liveModelCheck(if (ui.config.liveSameProvider) check else liveCheck, liveProvider),
                    current = ui.config.liveModel.removePrefix("models/"),
                    emptyLabel = liveProvider.liveDefaultModel.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.ai_default_model, it) },
                    onPick = { id -> model.update { it.copy(liveModel = id.removePrefix("models/")) } },
                    onDismiss = { sheet = null },
                )
            }
        }
        "live_voice" -> TextSheet(
            stringResource(R.string.meta_ai_live_ai) + " · " + stringResource(R.string.ai_tts_voice),
            ui.config.liveVoice,
            onSave = { name -> model.update { it.copy(liveVoice = name.trim()) } },
            onDismiss = { sheet = null },
            hint = ui.config.liveProvider?.liveDefaultVoice?.takeIf { it.isNotEmpty() } ?: "voice-id",
        )
    }
}

private fun liveModelCheck(base: KeyCheck, provider: Provider): KeyCheck {
    val known = provider.knownLiveModels.map { ModelInfo(it, it, 0L) }
    return when (base) {
        is KeyCheck.Works -> {
            val seen = HashSet<String>()
            val merged = ArrayList<ModelInfo>()
            for (m in known) {
                seen += m.id.removePrefix("models/")
                merged += m
            }
            for (m in base.models.filter { it.id.isLiveModelId() }) {
                val clean = m.id.removePrefix("models/")
                if (seen.add(clean)) merged += ModelInfo(clean, clean, m.created)
            }
            if (merged.isEmpty()) KeyCheck.Works(base.models) else KeyCheck.Works(merged)
        }
        KeyCheck.None -> if (known.isNotEmpty()) KeyCheck.Works(known) else KeyCheck.None
        else -> base
    }
}

@Composable
private fun keyWords(check: KeyCheck): Pair<String?, String?> = when (check) {
    KeyCheck.None -> null to null
    KeyCheck.Checking -> stringResource(R.string.ai_key_checking) to null
    is KeyCheck.Works -> pluralStringResource(R.plurals.ai_key_works, check.models.size, check.models.size) to null
    is KeyCheck.Refused -> null to stringResource(R.string.ai_key_refused, check.words)
    is KeyCheck.Failed -> null to stringResource(R.string.ai_key_failed, check.words)
}

/** The words for [why] and the page or sheet that fixes it, with [provider]'s pages; [pickModel] opens the model list. */
@Composable
private fun fixFor(why: Refusal, provider: Provider, pickModel: () -> Unit): Fix {
    val context = LocalContext.current
    fun page(url: String): () -> Unit = { context.openInBrowser(url) }

    @Composable
    fun link(words: Int, action: Int, url: String) =
        Fix(stringResource(words), stringResource(action).takeIf { url.isNotEmpty() }, page(url))
    return when (why) {
        Refusal.KEY -> link(R.string.ai_refused_key, R.string.ai_get_key, provider.keys)
        Refusal.CREDIT -> link(R.string.ai_refused_credit, R.string.ai_add_credit, provider.billing)
        Refusal.LIMIT -> if (provider == Provider.CHATGPT) {
            link(R.string.ai_chatgpt_limit_text, R.string.ai_chatgpt_manage, CHATGPT_USAGE)
        } else {
            link(R.string.ai_refused_limit, R.string.ai_see_limits, provider.limits)
        }
        Refusal.MODEL -> Fix(stringResource(R.string.ai_refused_model), stringResource(R.string.ai_pick_model), pickModel)
        Refusal.PLAN -> link(R.string.ai_chatgpt_not_eligible, R.string.ai_chatgpt_manage, CHATGPT_USAGE)
    }
}

@Composable
private fun providerName(p: Provider): String = if (p == Provider.OPENAI_COMPATIBLE) stringResource(R.string.ai_provider_other) else p.title

/** A line under a provider only where its name does not say how it is paid or reached. */
@Composable
private fun providerDetail(p: Provider): String? = when (p) {
    Provider.CHATGPT -> stringResource(R.string.ai_provider_chatgpt_sub)
    Provider.OPENAI -> stringResource(R.string.ai_provider_openai_sub)
    Provider.OPENAI_COMPATIBLE -> stringResource(R.string.ai_openai_compatible)
    else -> null
}

/**
 * The ChatGPT account: Continue with ChatGPT while signed out, with how the sign-in goes; signed in, the account,
 * that answers use its plan, and a reached limit.
 */
@Composable
private fun ChatGptRow(
    account: String, signIn: ChatGptSignIn, limited: Boolean, notShared: Boolean, check: KeyCheck, onStart: () -> Unit, onOpen: () -> Unit,
) {
    val title = stringResource(R.string.ai_chatgpt_account)
    if (account.isNotEmpty()) {
        val problem = keyWords(check).second
        ValueRow(
            title, account, onClick = onOpen,
            sub = stringResource(R.string.ai_chatgpt_using).takeIf { !limited && !notShared && problem == null },
            problem = when {
                limited -> stringResource(R.string.ai_chatgpt_limit)
                notShared -> stringResource(R.string.ai_chatgpt_not_shared)
                else -> problem
            },
            busy = check == KeyCheck.Checking,
        )
        return
    }
    val failed = signIn as? ChatGptSignIn.Failed
    RowFrame(
        title, onClick = null, busy = signIn is ChatGptSignIn.Finishing,
        sub = if (signIn is ChatGptSignIn.Waiting) stringResource(R.string.mcp_finish_in_browser) else null,
        problem = failed?.let {
            when (it.why) {
                ChatGptFailure.DECLINED -> stringResource(R.string.ai_chatgpt_declined)
                ChatGptFailure.NOT_ELIGIBLE -> stringResource(R.string.ai_chatgpt_not_eligible)
                ChatGptFailure.EXPIRED -> stringResource(R.string.ai_chatgpt_expired)
                ChatGptFailure.OTHER -> stringResource(R.string.ai_chatgpt_failed, it.words)
            }
        },
    ) {
        // Tapped again while the browser is out, it starts over: a closed tab is not a dead end.
        ActionPill(stringResource(R.string.ai_chatgpt_continue), onStart, Modifier.padding(start = 12.dp), enabled = signIn !is ChatGptSignIn.Finishing)
    }
}

/** The phone speaks a partner-language voice, and a glasses voice that runs session turns (sessionVoices). */
fun String?.phoneSpeaksVoice(sessionVoices: Set<String>): Boolean =
    this.isPhoneVoice() || (this != null && this in sessionVoices)

/** The provider's models, newest first, with the empty choice on top and a way to type an id it does not list. */
@Composable
private fun ModelSheet(title: String, check: KeyCheck, current: String, emptyLabel: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var typing by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    if (typing) {
        TextSheet(title, current, onSave = { onPick(it.trim()) }, onDismiss = onDismiss, hint = "model-id")
        return
    }
    VisorSheet(onDismiss) {
        SheetTitle(title)
        val models = (check as? KeyCheck.Works)?.models.orEmpty()
        if (models.size > 10) SearchField(query, { query = it }, stringResource(R.string.settings_filter), Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
        when (check) {
            KeyCheck.Checking -> Row(Modifier.padding(horizontal = SIDE, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner()
                Text(stringResource(R.string.ai_key_checking), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
            }
            is KeyCheck.Refused -> Text(stringResource(R.string.ai_key_refused, check.words), style = Visor.type.body, color = Visor.colors.signal, modifier = Modifier.padding(horizontal = SIDE, vertical = 8.dp))
            is KeyCheck.Failed -> Text(stringResource(R.string.ai_key_failed, check.words), style = Visor.type.body, color = Visor.colors.signal, modifier = Modifier.padding(horizontal = SIDE, vertical = 8.dp))
            else -> Unit
        }
        val needle = query.trim().lowercase()
        val shown = models.filter { needle.isEmpty() || needle in it.id.lowercase() || needle in it.name.lowercase() }
        LazyColumn(Modifier.heightIn(max = 560.dp)) {
            if (emptyLabel != null && needle.isEmpty()) item { ModelRow(emptyLabel, null, current.isBlank()) { onPick(""); onDismiss() } }
            items(shown.size) { i ->
                val m = shown[i]
                ModelRow(m.name, m.id.takeIf { it != m.name }, m.id == current) { onPick(m.id); onDismiss() }
            }
            item { ModelRow(stringResource(R.string.ai_other_model), null, false) { typing = true } }
        }
    }
}

/** The speech service's own voices when it lists them, else a typed voice ID (#154). */
@Composable
private fun VoiceSheet(voicesOf: suspend (AssistantConfig) -> List<String>, baseUrl: String, apiKey: String, ttsModel: String, current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val title = stringResource(R.string.ai_tts_voice)
    var voices by remember { mutableStateOf<List<String>?>(null) }
    var typing by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(baseUrl, apiKey, ttsModel) {
        voices = voicesOf(AssistantConfig(ttsBaseUrl = baseUrl, ttsApiKey = apiKey, ttsModel = ttsModel))
    }
    if (typing || voices?.isEmpty() == true) {
        TextSheet(title, current, onSave = { onPick(it.trim()) }, onDismiss = onDismiss, hint = "voice-id")
        return
    }
    VisorSheet(onDismiss) {
        SheetTitle(title)
        val list = voices
        if (list == null) {
            Row(Modifier.padding(horizontal = SIDE, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner()
                Text(stringResource(R.string.ai_key_checking), style = Visor.type.body, color = Visor.colors.textSecondary, modifier = Modifier.padding(start = 12.dp))
            }
            return@VisorSheet
        }
        if (list.size > 10) SearchField(query, { query = it }, stringResource(R.string.settings_filter), Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
        val needle = query.trim().lowercase()
        val shown = list.filter { needle.isEmpty() || needle in it.lowercase() }
        LazyColumn(Modifier.heightIn(max = 560.dp)) {
            if (needle.isEmpty()) item { ModelRow(stringResource(R.string.ai_tts_voice_default), null, current.isBlank()) { onPick(""); onDismiss() } }
            items(shown.size) { i -> ModelRow(shown[i], null, shown[i] == current) { onPick(shown[i]); onDismiss() } }
            item { ModelRow(stringResource(R.string.ai_other_voice), null, false) { typing = true } }
        }
    }
}

@Composable
private fun ModelRow(name: String, id: String?, on: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().semantics { selected = on }.clickable(onClick = onClick).padding(horizontal = SIDE, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Visor.type.body, color = Visor.colors.textPrimary)
            if (id != null) KeyLine(id)
        }
        if (on) Icon(VisorIcons.Check, null, Modifier.padding(start = 12.dp).size(22.dp), tint = Color.White)
    }
}

/** A language's own name: "Русский (Россия)". */
private fun languageName(tag: String): String = Locale.forLanguageTag(tag).ownName()

@Composable
internal fun AssistantPhase.words(): String? = when (this) {
    AssistantPhase.OFF -> null
    AssistantPhase.WAITING -> stringResource(R.string.ai_phase_waiting)
    AssistantPhase.REGISTERING -> stringResource(R.string.ai_phase_registering)
    AssistantPhase.LISTENING -> stringResource(R.string.ai_phase_listening)
    AssistantPhase.THINKING -> stringResource(R.string.ai_phase_thinking)
    AssistantPhase.SPEAKING -> stringResource(R.string.ai_phase_speaking)
}
