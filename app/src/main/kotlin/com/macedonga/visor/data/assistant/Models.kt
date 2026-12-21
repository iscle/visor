package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.api.errorMessage
import com.macedonga.visor.data.http.call
import com.macedonga.visor.data.http.read
import com.macedonga.visor.data.http.text
import com.macedonga.visor.data.http.within
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.assistant.ANTHROPIC_API
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.ModelInfo
import com.macedonga.visor.domain.model.assistant.ModelsError
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseLong
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import java.net.URLEncoder
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient

internal fun anthropicHeaders(key: String) =
    mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01")

internal fun bearerHeaders(key: String) =
    if (key.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer $key")

/** The models a provider offers, asked of it over [http]. */
class ModelList @Inject constructor(private val http: OkHttpClient, @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher) {
    /**
     * The models the configured provider offers, newest first. Asking also proves the key: a refused key throws
     * [ModelsError] with [ModelsError.refused] set. The ChatGPT plan lists its own, through [plan].
     */
    suspend fun list(config: AssistantConfig, plan: ChatGptPlan? = null): List<ModelInfo> =
        withContext(ioDispatcher) {
            when (config.provider) {
                Provider.CHATGPT -> checkNotNull(plan) { "no ChatGPT sign-in" }.models()
                Provider.CLAUDE -> {
                    val headers = anthropicHeaders(config.apiKey)
                    val all = mutableListOf<ModelInfo>()
                    var after: String? = null
                    do {
                        val page =
                            VisorJson.decodeFromString<ModelPage>(get("$ANTHROPIC_API/models?limit=1000" + (after?.let {
                                "&after_id=" + URLEncoder.encode(
                                    it,
                                    "UTF-8"
                                )
                            } ?: ""), headers))
                        page.data.mapTo(all) {
                            ModelInfo(
                                it.id,
                                it.displayName.ifEmpty { it.id },
                                created(it.createdAt)
                            )
                        }
                        after = if (page.hasMore) page.lastId.ifEmpty { null } else null
                    } while (after != null)
                    all
                }

                else -> {
                    val page = VisorJson.decodeFromString<ModelPage>(
                        get(
                            config.api.trimEnd('/') + "/models",
                            bearerHeaders(config.apiKey)
                        )
                    )
                    page.data.map { ModelInfo(it.id, it.id, it.created) }
                }
            }.sortedByDescending { it.created }
        }

    /** A list of models: Anthropic's, in pages, or an OpenAI-compatible server's. */
    private fun created(iso: String): Long =
        runCatching { Instant.parse(iso).epochSecond }.getOrDefault(0L)

    private suspend fun get(url: String, headers: Map<String, String>): String {
        val (code, text) = http.within(5_000, 15_000).call(url, headers)
            .read { it.code to it.text() }
        if (code !in 200..299) {
            val message = errorMessage(text) ?: text.take(200)
            throw ModelsError(
                refused = code == 401 || code == 403,
                message = message.ifEmpty { "HTTP $code" },
                why = refusalOf(code, text)
            )
        }
        return text
    }
}

@Serializable
private class ModelPage(
    @Serializable(LooseList::class) val data: List<Entry> = emptyList(),
    @SerialName("has_more") @Serializable(LooseBoolean::class) val hasMore: Boolean = false,
    @SerialName("last_id") @Serializable(LooseString::class) val lastId: String = "",
) {
    @Serializable
    class Entry(
        val id: String,
        @SerialName("display_name") @Serializable(LooseString::class) val displayName: String = "",
        @SerialName("created_at") @Serializable(LooseString::class) val createdAt: String = "",
        @Serializable(LooseLong::class) val created: Long = 0,
    )
}
