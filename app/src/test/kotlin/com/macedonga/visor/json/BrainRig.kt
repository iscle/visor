package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.OwnDisk
import com.macedonga.visor.data.assistant.AppTool
import com.macedonga.visor.data.assistant.AppTools
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.Exchange
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpServerRepository
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.model.assistant.ModelRefused
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.testScopes
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals

/** A ModelConversation over the app's real stores, a phone that only writes down, and whatever [FakeHttp] answers. */
class BrainRig(memories: String? = null, apps: List<AppTool> = emptyList(), change: AssistantConfig.() -> AssistantConfig) {
    val disk = OwnDisk()
    val store = DefaultAssistantConfigRepository(disk.stores).apply { update { it.change() } }
    private val dir = File(context.filesDir, "assistant").apply { mkdirs() }
    val diary = memories.let { m ->
        m?.let { File(dir, "memories.json").writeText(it) }
        DefaultDiaryRepository(dir, testScopes())
    }
    val phone = FakePhone()
    val servers = DefaultMcpServerRepository(disk.stores)
    val plan = DefaultChatGptRepository(disk.stores, store, FakeHttp.ktor, FakeHttp.client, testScopes())
    // The hub has a client of its own: an icon it looks for would take a reply meant for the model.
    val brain = ModelConversation(store, diary, DefaultMcpRepository(context, servers, OkHttpClient(), testScopes()), phone, AppTools { apps }, plan, phone, FakeHttp.ktor, ioDispatcher = Dispatchers.IO)

    /** The answer's text, or "! why" when there was none. Text that is not the JSON expected fails as "! unreadable". */
    fun ask(question: String = "How tall is it?", past: List<Exchange> = emptyList(), image: ByteArray? = null, audio: ByteArray? = null): String =
        outcome { brain.answer(question, Locale.US, past, image, audio = audio).text }

    companion object {
        val PAST = listOf(
            Exchange("What is this?", "A tower."),
            Exchange("", "I turned it \"on\" / off.", listOf(ToolAction("Home", "Light · Kitchen", true), ToolAction("", "Call · Anna", false))),
        )
        val JPEG = byteArrayOf(-1, -40, -1, 1, 2, 3)
        val WAV = "RIFF....WAVE".toByteArray()

        fun outcome(block: suspend () -> String): String = try {
            runBlocking { block() }
        } catch (e: ModelRefused) {
            "! ${e.message} (${e.why})"
        } catch (e: IllegalStateException) {
            "! ${e.message}"
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            "! unreadable"
        }
    }
}

/**
 * One request as it left: where to, the headers that carry meaning, and the body. The length is checked against the
 * body here and not kept: the prompt names the day, so it moves from one day to the next.
 */
fun FakeHttp.Request.seen(): JsonElement {
    header("Content-Length")?.let { assertEquals("Content-Length of $this", body.toByteArray().size, it.toInt()) }
    return JsonObject(linkedMapOf(
        "request" to JsonPrimitive(toString()),
        "headers" to JsonObject(headers.filterKeys { !it.equals("Content-Length", true) }.mapValues { JsonPrimitive(it.value) }.toSortedMap()),
        "body" to if (body.isEmpty()) JsonPrimitive("") else Golden.parse(body),
    ))
}

/** Every request so far against golden [name], one file each from the second. */
fun checkRequests(name: String, vararg unfold: String) {
    FakeHttp.requests.toList().also { check(it.isNotEmpty()) }.forEachIndexed { i, r ->
        Golden.check(if (i == 0) name else "$name-${i + 1}", r.seen()) { Golden.clock(Golden.unfold(it, *unfold)) }
    }
}

fun DefaultMcpServerRepository.only(server: McpServer) = add(server)
