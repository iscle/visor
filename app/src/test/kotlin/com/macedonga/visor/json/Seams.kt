package com.macedonga.visor.json

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.JsonReach
import com.macedonga.visor.data.assistant.AppTool
import com.macedonga.visor.data.assistant.Assistant
import com.macedonga.visor.data.assistant.AssistantConfigStore
import com.macedonga.visor.data.assistant.ChatGptPlan
import com.macedonga.visor.data.assistant.GlassesTool
import com.macedonga.visor.data.assistant.GlassesToolbox
import com.macedonga.visor.data.assistant.HandsetTools
import com.macedonga.visor.data.assistant.LiveToolOutcome
import com.macedonga.visor.data.assistant.LiveToolset
import com.macedonga.visor.data.assistant.PhoneTools
import com.macedonga.visor.data.assistant.ToolDescription
import com.macedonga.visor.data.assistant.glassesToolbox
import com.macedonga.visor.data.assistant.mcp.Authorizer
import com.macedonga.visor.data.assistant.mcp.ExposedTool
import com.macedonga.visor.data.assistant.mcp.McpConnection
import com.macedonga.visor.data.assistant.mcp.McpHub
import com.macedonga.visor.data.assistant.toolDescriptions
import com.macedonga.visor.data.backup.Backups
import com.macedonga.visor.data.toolkit.ToolkitStore
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.model.assistant.McpTool
import com.macedonga.visor.domain.model.assistant.OAuthGrant
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.model.assistant.Transport
import com.macedonga.visor.domain.model.backup.BackupFile
import com.macedonga.visor.domain.model.settings.Control
import com.macedonga.visor.domain.model.settings.SettingSpec
import com.macedonga.visor.domain.model.settings.parseSchema
import dagger.hilt.EntryPoints
import dagger.hilt.android.EntryPointAccessors
import java.lang.reflect.InvocationTargetException
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Deferred
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * The one file of these tests that names org.json: where the app's own functions take or give its types, the tests hand
 * over and get back text. When the app's types change, change this file and no test.
 */
object Seams {
    fun o(json: String) = JSONObject(json)
    fun a(json: String) = JSONArray(json)

    fun appTool(name: String, app: String, help: String, schema: String, run: suspend (String) -> ToolResult) =
        AppTool(name, app, help, o(schema)) { run(it.toString()) }

    fun glassesTools(
        advertised: List<String>, descriptions: Map<String, Pair<String, String>>? = null, call: suspend (String, String) -> ToolResult,
    ): GlassesToolbox? = glassesToolbox(
        advertised, { full, input -> call(full, input.toString()) },
        descriptions?.let { d -> { _ -> d.mapValues { ToolDescription(it.value.first, o(it.value.second)) } } },
    )

    /** Live AI's tools; [call] gets the arguments as text. */
    internal fun liveTools(instructions: String, openAi: String, gemini: String, call: suspend (String, String, ByteArray?) -> LiveToolOutcome) =
        LiveToolset(instructions, a(openAi), a(gemini)) { name, input, frame -> call(name, input.toString(), frame) }

    internal fun openAiTools(t: LiveToolset) = t.openAiTools.toString()
    internal fun geminiTools(t: LiveToolset) = t.geminiDeclarations.toString()
    internal suspend fun run(t: LiveToolset, name: String, input: String, frame: ByteArray?) = t.call(name, o(input), frame)

    fun exportSlots(s: AssistantConfigStore) = s.exportSlots().toString()
    fun importSlots(s: AssistantConfigStore, json: String) = s.importSlots(o(json))
    fun exportLiveSlots(s: AssistantConfigStore) = s.exportLiveSlots().toString()
    fun importLiveSlots(s: AssistantConfigStore, json: String) = s.importLiveSlots(o(json))

    fun importPlan(plan: ChatGptPlan, state: String) = plan.importState(o(state))
    /** A connection to [url]; what the server says by itself goes to [heard], as text. */
    internal fun mcp(url: String, scope: CoroutineScope, hint: Transport = Transport.AUTO, heard: MutableList<String> = ArrayList()): McpConnection {
        val http = OkHttpClient()
        val auth = object : Authorizer {
            override suspend fun headers() = mapOf("Authorization" to "Bearer mcp-test")
            override suspend fun recover(challenge: String?) = false
        }
        return McpConnection(url.toHttpUrl(), hint, http, http, auth, scope, "9.9") { heard += it.toString() }
    }

    internal suspend fun call(c: McpConnection, tool: String, arguments: String) = c.call(tool, o(arguments), 10_000)
    fun schema(t: McpTool) = t.schema.toString()
    suspend fun call(hub: McpHub, t: ExposedTool, arguments: String, photo: ByteArray? = null) = hub.call(t, o(arguments), photo)
    fun server(s: McpServer) = s.toJson().toString()
    fun server(json: String) = McpServer.from(o(json))
    fun grant(json: String) = OAuthGrant.from(o(json))

    fun backup(b: Backups, keys: Boolean) = b.build(keys).toString()
    fun restore(b: Backups, json: String, encrypted: Boolean) = b.startRestore(o(json), encrypted)

    /** A backup file's JSON, null for no backup of Visor's. */
    suspend fun open(b: Backups, uri: String): Pair<BackupFile, String>? = b.read(uri)?.let { f ->
        f to when (f) { is BackupFile.Plain -> f.data.toString(); is BackupFile.Encrypted -> f.envelope.toString() }
    }
    suspend fun decrypt(b: Backups, envelope: String, passphrase: String) = b.decrypt(o(envelope), passphrase.toCharArray()).toString()

    fun importToolkit(t: ToolkitStore, json: String) = t.importState(o(json))
    fun exportToolkit(t: ToolkitStore) = t.exportState()?.toString()

    /** Help and schema by name, as the glasses described them; null schema text never happens. */
    fun described(json: String): Map<String, Pair<String, String>> = toolDescriptions(json).mapValues { it.value.help to it.value.schema.toString() }
    fun schema(t: GlassesTool) = t.schema.toString()
    suspend fun call(b: GlassesToolbox, full: String, input: String) = b.call(full, o(input))

    /** A phone's tools as one JSON list, and one of them run. */
    internal fun tools(p: PhoneTools) = listed(p.tools)
    internal fun tools(h: HandsetTools) = listed(h.tools)
    private fun listed(tools: List<Triple<String, String, JSONObject>>) =
        JSONArray(tools.map { (name, help, schema) -> JSONObject().put("name", name).put("help", help).put("schema", schema) }).toString()
    internal suspend fun run(p: PhoneTools, name: String, input: String) = p.run(name, o(input))
    internal suspend fun run(h: HandsetTools, name: String, input: String) = h.run(name, o(input))

    fun schema(t: AppTool) = t.schema.toString()
    suspend fun run(t: AppTool, input: String) = t.run(o(input))

    /** A tool call the assistant makes over the glasses' own link. */
    suspend fun glassesCall(a: Assistant, link: Any, full: String, input: String) = Private.suspending(a, "glassesCall", link, full, o(input)) as ToolResult
    @Suppress("UNCHECKED_CAST")
    suspend fun describeTools(a: Assistant, link: Any, names: List<String>) =
        (Private.suspending(a, "describeTools", link, names) as Map<String, ToolDescription>).mapValues { it.value.help to it.value.schema.toString() }

    fun spec(json: String) = Private.call(Class.forName("com.macedonga.visor.data.glasses.settings.SettingSpecKt"), "parseSpec", o(json)) as SettingSpec
    fun protoSchema(json: String) = parseSchema(o(json))
    fun protoSchema(c: Control.Structured) = parseSchema(c.schema)

    suspend fun respond(plan: ChatGptPlan, body: String) = plan.respond(o(body)).toString()
    fun exportPlan(plan: ChatGptPlan): String? = plan.exportState()?.toString()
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

/** The app's graph; [restarted] is a second one over the same files, as after the process died. */
fun reach(): JsonReach = EntryPointAccessors.fromApplication(context, JsonReach::class.java)

fun restarted(): JsonReach = EntryPoints.get(
    com.macedonga.visor.DaggerVisorApp_HiltComponents_SingletonC.builder()
        .applicationContextModule(dagger.hilt.android.internal.modules.ApplicationContextModule(context)).build(),
    JsonReach::class.java,
)

/** Waits for [done], running the main looper: for work the app does on its own threads. */
fun <T : Any> await(what: String, done: () -> T?): T {
    val until = System.nanoTime() + 20_000_000_000
    while (System.nanoTime() < until) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        done()?.let { return it }
        Thread.sleep(5)
    }
    throw AssertionError("$what never came")
}

fun awaitTrue(what: String, done: () -> Boolean) { await(what) { if (done()) true else null } }

/** What this gives, within 20 seconds: what breaks fails the test rather than hang it. */
suspend fun <T> Deferred<T>.soon(): T = withTimeout(20_000) { await() }
