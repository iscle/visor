package com.macedonga.visor.json

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.AppDisk
import com.macedonga.visor.JsonReach
import com.macedonga.visor.data.assistant.AppTool
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.DefaultChatGptRepository
import com.macedonga.visor.data.assistant.GlassesTool
import com.macedonga.visor.data.assistant.GlassesToolbox
import com.macedonga.visor.data.assistant.HandsetTools
import com.macedonga.visor.data.assistant.LiveSlot
import com.macedonga.visor.data.assistant.LiveToolOutcome
import com.macedonga.visor.data.assistant.LiveToolset
import com.macedonga.visor.data.assistant.PhoneTools
import com.macedonga.visor.data.assistant.ProviderSlot
import com.macedonga.visor.data.assistant.ToolDescription
import com.macedonga.visor.data.assistant.ToolSpec
import com.macedonga.visor.data.assistant.mcp.Authorizer
import com.macedonga.visor.data.assistant.svc15.GlassesToolCalls
import com.macedonga.visor.data.assistant.svc15.Svc15Link
import com.macedonga.visor.data.assistant.svc15.Svc15Session
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.ExposedTool
import com.macedonga.visor.data.assistant.mcp.McpConnection
import com.macedonga.visor.data.assistant.toToolDescriptions
import com.macedonga.visor.data.backup.DefaultBackupRepository
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.settings.DefaultGlassesSettingsRepository
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.data.identity.token.WebLoginSource
import com.macedonga.visor.data.toolkit.ToolkitStore
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.model.assistant.McpTool
import com.macedonga.visor.domain.model.assistant.OAuthGrant
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.model.assistant.Transport
import com.macedonga.visor.domain.model.backup.BackupFile
import com.macedonga.visor.domain.model.settings.Control
import com.macedonga.visor.domain.model.settings.SettingSpec
import com.macedonga.visor.domain.model.settings.toProtoSchema
import com.macedonga.visor.domain.util.LooseMap
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.wholeNumbers
import com.macedonga.visor.graph
import dagger.hilt.android.EntryPointAccessors
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.robolectric.shadows.ShadowLooper

/**
 * The one file of these tests that names org.json: where the app's own functions take or give its types, the tests hand
 * over and get back text. When the app's types change, change this file and no test.
 */
object Seams {
    /** A tool's arguments, as Brain hands them on. */
    private fun given(json: String) = k(json).wholeNumbers() as JsonObject
    private fun k(json: String) = VisorJson.parseToJsonElement(json) as JsonObject

    fun appTool(name: String, app: String, help: String, schema: String, run: suspend (String) -> ToolResult) =
        AppTool(name, app, help, k(schema)) { run(it.toString()) }

    fun glassesTools(
        advertised: List<String>, descriptions: Map<String, Pair<String, String>>? = null, call: suspend (String, String) -> ToolResult,
    ): GlassesToolbox? = GlassesToolbox.of(
        advertised, { full, input -> call(full, input.toString()) },
        descriptions?.let { d -> { _ -> d.mapValues { ToolDescription(it.value.first, k(it.value.second)) } } },
    )

    /** Live AI's tools; [call] gets the arguments as text. */
    internal fun liveTools(instructions: String, openAi: String, gemini: String, call: suspend (String, String, ByteArray?) -> LiveToolOutcome) =
        LiveToolset(instructions, VisorJson.decodeFromString(openAi), VisorJson.decodeFromString(gemini)) { name, input, frame -> call(name, input.toString(), frame) }

    internal fun openAiTools(t: LiveToolset) = VisorJson.encodeToString(t.functions)
    internal fun geminiTools(t: LiveToolset) = VisorJson.encodeToString(t.geminiFunctions)
    internal suspend fun run(t: LiveToolset, name: String, input: String, frame: ByteArray?) = t.call(name, given(input), frame)

    fun exportSlots(s: DefaultAssistantConfigRepository) = VisorJson.encodeToString(s.exportSlots())
    fun importSlots(s: DefaultAssistantConfigRepository, json: String) = s.importSlots(VisorJson.decodeFromString(LooseMap(String.serializer(), ProviderSlot.serializer()), json))
    fun exportLiveSlots(s: DefaultAssistantConfigRepository) = VisorJson.encodeToString(s.exportLiveSlots())
    fun importLiveSlots(s: DefaultAssistantConfigRepository, json: String) = s.importLiveSlots(VisorJson.decodeFromString(LooseMap(String.serializer(), LiveSlot.serializer()), json))

    fun importPlan(plan: DefaultChatGptRepository, state: String) = plan.importState(VisorJson.decodeFromString(state))
    /** A connection to [url]; what the server says by itself goes to [heard], as text. */
    internal fun mcp(url: String, scope: CoroutineScope, hint: Transport = Transport.AUTO, heard: MutableList<String> = ArrayList()): McpConnection {
        val http = OkHttpClient()
        val auth = object : Authorizer {
            override suspend fun headers() = mapOf("Authorization" to "Bearer mcp-test")
            override suspend fun recover(challenge: String?) = false
        }
        return McpConnection(url.toHttpUrl(), hint, http, http, auth, scope, "9.9") { heard += VisorJson.encodeToString(it) }
    }

    internal suspend fun call(c: McpConnection, tool: String, arguments: String) = c.call(tool, given(arguments), 10_000)
    fun schema(t: McpTool) = t.schema.toString()
    suspend fun call(hub: DefaultMcpRepository, t: ExposedTool, arguments: String, photo: ByteArray? = null) = hub.call(t, given(arguments), photo)
    fun server(s: McpServer) = VisorJson.encodeToString(s)
    fun server(json: String) = VisorJson.decodeFromString<McpServer>(json)
    fun grant(json: String) = VisorJson.decodeFromString<OAuthGrant>(json)

    fun backup(b: DefaultBackupRepository, keys: Boolean) = runBlocking { b.build(keys) }.toString()
    fun restore(b: DefaultBackupRepository, json: String, encrypted: Boolean) = b.startRestore(k(json), encrypted)

    /** A backup file's JSON, null for no backup of Visor's. */
    suspend fun open(b: DefaultBackupRepository, uri: String): Pair<BackupFile, String>? = b.read(uri)?.let { f ->
        f to when (f) { is BackupFile.Plain -> f.data.toString(); is BackupFile.Encrypted -> f.envelope.toString() }
    }
    suspend fun decrypt(b: DefaultBackupRepository, envelope: String, passphrase: String) = b.decrypt(k(envelope), passphrase.toCharArray()).toString()

    fun importToolkit(t: ToolkitStore, json: String) = t.importState(VisorJson.decodeFromString(json))
    fun exportToolkit(t: ToolkitStore) = t.exportState()?.let { VisorJson.encodeToString(it) }

    /** Help and schema by name, as the glasses described them; null schema text never happens. */
    fun described(json: String): Map<String, Pair<String, String>> = json.toToolDescriptions().mapValues { it.value.help to it.value.schema.toString() }
    fun schema(t: GlassesTool) = t.schema.toString()
    suspend fun call(b: GlassesToolbox, full: String, input: String) = b.call(full, given(input))

    /** A phone's tools as one JSON list, and one of them run. */
    internal fun tools(p: PhoneTools) = listed(p.tools)
    internal fun tools(h: HandsetTools) = listed(h.tools)
    private fun listed(tools: List<ToolSpec>) =
        JsonArray(tools.map { JsonObject(mapOf("name" to JsonPrimitive(it.name), "help" to JsonPrimitive(it.help), "schema" to it.schema)) }).toString()
    internal suspend fun run(p: PhoneTools, name: String, input: String) = p.run(name, given(input))
    internal suspend fun run(h: HandsetTools, name: String, input: String) = h.run(name, given(input))

    fun schema(t: AppTool) = t.schema.toString()
    suspend fun run(t: AppTool, input: String) = t.run(given(input))

    /** The assistant's calls to the glasses' own tools, and a link of its own for them on [mux]'s [m0]. */
    internal fun glassesTools(a: DefaultAssistantRepository) = Private.get(a, "tools") as GlassesToolCalls
    internal suspend fun link(a: DefaultAssistantRepository, mux: DataXConnection, m0: Int): Svc15Link =
        (Private.get(a, "session") as Svc15Session).let { s -> s.newLink(mux).also { s.messages(it, m0) } }

    /** A tool call the assistant makes over the glasses' own link. */
    internal suspend fun glassesCall(t: GlassesToolCalls, link: Svc15Link, full: String, input: String) = t.glassesCall(link, full, given(input))
    internal suspend fun describeTools(t: GlassesToolCalls, link: Svc15Link, names: List<String>) =
        t.describeTools(link, names).mapValues { it.value.help to it.value.schema.toString() }

    fun spec(json: String) = Private.call(DefaultGlassesSettingsRepository.Companion, "parseSpec", VisorJson.parseToJsonElement(json)) as SettingSpec
    fun protoSchema(json: String) = k(json).toProtoSchema()
    fun protoSchema(c: Control.Structured) = c.schema.toProtoSchema()

    suspend fun respond(plan: DefaultChatGptRepository, body: String) = VisorJson.encodeToString(plan.respond(VisorJson.decodeFromString(body)))
    fun exportPlan(plan: DefaultChatGptRepository): String? = plan.exportState()?.let { VisorJson.encodeToString(it) }
}

/** Everything these tests reach by reflection goes through here. */
object Private {
    fun get(target: Any, field: String): Any? = fieldOf(target.javaClass, field).get(target)
    fun set(target: Any, field: String, value: Any?) = fieldOf(target.javaClass, field).set(target, value)
    fun static(type: Class<*>, field: String): Any? = fieldOf(type, field).get(null)

    /** Calls the one method named [name] with as many parameters as [args]; [target] is a class for a static one. */
    fun call(target: Any, name: String, vararg args: Any?): Any? {
        val type = target as? Class<*> ?: target.javaClass
        val m = generateSequence<Class<*>>(type) { it.superclass }.flatMap { it.declaredMethods.asSequence() }
            .single { (it.name == name || it.name.startsWith("$name\$")) && !it.name.endsWith("\$default") && it.parameterCount == args.size }
        m.isAccessible = true
        return try {
            m.invoke(if (target is Class<*>) null else target, *args)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    /** [call] for a suspend function. */
    suspend fun suspending(target: Any, name: String, vararg args: Any?): Any? = suspendCoroutineUninterceptedOrReturn { call(target, name, *args, it) }

    /** A new [inner] of [outer], an inner class. */
    fun inner(outer: Any, inner: String, vararg args: Any?): Any =
        outer.javaClass.declaredClasses.single { it.simpleName == inner }.declaredConstructors.single { it.parameterCount == args.size + 1 }
            .apply { isAccessible = true }.newInstance(outer, *args)

    private fun fieldOf(type: Class<*>, name: String) = generateSequence<Class<*>>(type) { it.superclass }
        .firstNotNullOf { c -> c.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }
}

val context: Context get() = ApplicationProvider.getApplicationContext()

/** The app's graph; [restarted] is the next one over the same files, as after the process died. */
fun reach(): JsonReach = EntryPointAccessors.fromApplication(context, JsonReach::class.java).also { graph() }

fun restarted(): JsonReach {
    AppDisk.reopen()
    return reach()
}

/** Waits for [done], running the main looper: for work the app does on its own threads. */
fun <T : Any> await(what: String, done: () -> T?): T {
    val until = System.nanoTime() + 20_000_000_000
    while (System.nanoTime() < until) {
        ShadowLooper.idleMainLooper()
        done()?.let { return it }
        Thread.sleep(5)
    }
    throw AssertionError("$what never came")
}

fun awaitTrue(what: String, done: () -> Boolean) { await(what) { if (done()) true else null } }

/** This login's token for the run, as if Meta had handed it, with no exchange. */
@Suppress("UNCHECKED_CAST")
fun WebLoginSource.holdToken(token: Token?) = (Private.get(this, "token") as AtomicReference<Token?>).set(token)

/** The token this login holds for the run. */
fun WebLoginSource.heldToken(): Token? = (Private.get(this, "token") as AtomicReference<*>).get() as Token?

/** What this gives, within 20 seconds: what breaks fails the test rather than hang it. */
suspend fun <T> Deferred<T>.soon(): T = withTimeout(20_000) { await() }
