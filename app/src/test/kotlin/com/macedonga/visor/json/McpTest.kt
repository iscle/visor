package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.OwnDisk
import com.macedonga.visor.data.assistant.api.InitializeResult
import com.macedonga.visor.data.assistant.api.ListToolsResult
import com.macedonga.visor.data.assistant.mcp.AuthServer
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpServerRepository
import com.macedonga.visor.data.assistant.mcp.OAuth
import com.macedonga.visor.data.assistant.mcp.RedirectRefused
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.domain.model.assistant.AuthKind
import com.macedonga.visor.domain.model.assistant.McpException
import com.macedonga.visor.domain.model.assistant.McpServer
import com.macedonga.visor.domain.model.assistant.McpStatus
import com.macedonga.visor.domain.model.assistant.OAuthGrant
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.model.assistant.Transport
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.json.BrainRig.Companion.JPEG
import com.macedonga.visor.json.LocalServer.Reply
import com.macedonga.visor.json.LocalServer.Request
import com.macedonga.visor.testScopes
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The person's MCP servers: the protocol on both transports, what is made of odd servers, signing in, and the list kept. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McpTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: LocalServer? = null

    @After fun end() {
        scope.cancel()
        server?.close()
    }

    private fun serve(answer: (Request) -> Reply) = LocalServer(answer).also { server = it }
    private fun obj(r: Request) = Golden.parse(r.body) as JsonObject
    private fun method(r: Request) = r.body.takeIf { it.startsWith("{") }?.let { (obj(r)["method"] as? JsonPrimitive)?.content }
    private fun id(r: Request) = obj(r)["id"].toString()
    private fun result(r: Request, result: String) = Reply(body = """{"jsonrpc":"2.0","id":${id(r)},"result":$result}""")

    private val hello = """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"home","title":"Home \/ Casa","version":"1.0",
        "websiteUrl":"https://h.test","icons":[{"src":"https://h.test/i.png","mimeType":"image/png","sizes":["48x48"]},{"mimeType":"x"},"junk"]},"instructions":"Be \"nice\"."}"""

    /** A Streamable HTTP server that answers initialize, and the rest by [more]. */
    private fun mcp(more: (Request, String) -> Reply) = serve { r ->
        when (val m = method(r)) {
            null -> Reply(404, "")
            "initialize" -> result(r, hello)
            "notifications/initialized" -> Reply(202, "")
            else -> more(r, m)
        }
    }

    private fun failure(block: suspend () -> Any?): String = try {
        runBlocking { block() }.toString()
    } catch (e: McpException) {
        "! ${e.kind}: ${e.message}"
    }

    @Test fun `a session - what is sent, and the tools and answers read`() {
        val s = serve { r ->
            val params = r.body.takeIf { it.isNotEmpty() }?.let { obj(r)["params"] as? JsonObject }
            when (method(r)) {
                "initialize" -> Reply(body = "[" + result(r, hello).body + "]", headers = listOf("Mcp-Session-Id" to "s/1"))
                "tools/list" -> if (params == null) result(r, """{"tools":[{"name":"light.on","title":null,"description":"Turn on \/ off","annotations":{"title":"Light","readOnlyHint":"true"},
                        "inputSchema":{"type":"object","properties":{"z":{"type":"integer","default":1.0},"a":{}},"x-more":{"deep":[1,null]}}},{"name":""},{"title":"nameless"},"junk",null],"nextCursor":"p/2"}""")
                    else result(r, """{"tools":[{"name":"bare"},{"name":5,"description":null,"inputSchema":null,"annotations":null},{"name":"ref","inputSchema":{"type":"object","${'$'}ref":"#/x"}}],"nextCursor":null}""")
                "tools/call" -> result(r, """{"content":[{"type":"text","text":"on"}]}""")
                else -> Reply(202, "")
            }
        }
        val c = Seams.mcp(s.url + "/mcp", scope)
        val tools = runBlocking { c.tools() }
        assertEquals(listOf("light.on|Light|Turn on / off|true", "bare|||false", "5|||false", "ref|||false"), tools.map { "${it.name}|${it.title}|${it.description}|${it.readOnly}" })
        Golden.check("mcp/schemas", "[" + tools.joinToString(",") { Seams.schema(it) } + "]")
        val info = c.info!!
        assertEquals("Home / Casa|1.0|2025-06-18|Be \"nice\".|https://h.test|STREAMABLE", info.run { listOf(name, version, protocol, instructions, website, transport).joinToString("|") })
        assertEquals("[IconRef(src=https://h.test/i.png, mimeType=image/png, sizes=[\"48x48\"], theme=)]", info.icons.toString())
        assertEquals(ToolResult("on", false), runBlocking { Seams.call(c, "light.on", """{"z":2.0,"url":"a/b","n":null}""") })
        // In the order sent, and keys in JSON-RPC's usual order.
        val sent = s.requests.map { r ->
            JsonObject(mapOf("session" to JsonPrimitive(r.header("mcp-session-id")), "version" to JsonPrimitive(r.header("mcp-protocol-version")), "auth" to JsonPrimitive(r.header("authorization")), "body" to Golden.parse(r.body)))
        }
        assertEquals(5, sent.size)
        Golden.check("mcp/session", JsonArray(sent), ordered = true)
        assertEquals("application/json, text/event-stream", s.requests[0].header("accept"))
        assertTrue(s.requests[0].header("content-type")!!.startsWith("application/json"))
    }

    @Test fun `what a tool gave back, as the model reads it`() {
        val answers = LinkedBlockingQueue<String>()
        val s = mcp { r, _ -> result(r, answers.poll()!!) }
        val c = Seams.mcp(s.url, scope)
        fun reading(result: String) = run { answers += result; runBlocking { Seams.call(c, "t", "{}") }.let { (if (it.isError) "E " else "") + it.text } }
        assertEquals("a\n5\n\n[image, image/png]\n[audio, ]\nthe text\n[resource file:///x]\nDoc https://d.test/a", reading("""{"content":[{"type":"text","text":"a"},{"type":"text","text":5},{"type":"text","text":null},
            {"type":"image","mimeType":"image/png","data":"x"},{"type":"audio"},{"type":"resource","resource":{"uri":"u","text":"the text"}},{"type":"resource","resource":{"uri":"file:///x"}},{"type":"resource"},
            {"type":"resource_link","name":"Doc","uri":"https://d.test/a"},{"type":"new"},"junk",null],"isError":false}"""))
        // The model reads this as text.
        assertEquals("""{"url":"https://a.b","whole":45.0,"half":0.50,"big":12345678901,"n":null,"e":"è \"q\" \n"}""", reading("""{"structuredContent":{"url":"https://a.b","whole":45.0,"half":0.50,"big":12345678901,"n":null,"e":"\u00e8 \"q\" \n"}}"""))
        assertEquals("E Done.", reading("""{"isError":true}"""))
        assertEquals("E Done.", reading("""{"content":null,"isError":"true","structuredContent":[1]}"""))
        assertEquals("Done.", reading("""{"content":"text","isError":1}"""))
        assertEquals("x".repeat(16_000) + "\n[cut: 5 more characters]", reading("""{"content":[{"type":"text","text":"${"x".repeat(16_005)}"}]}"""))
    }

    @Test fun `an odd field costs only itself`() {
        val tools = VisorJson.decodeFromString<ListToolsResult>("""{"tools":[{"name":"a","annotations":"x"}]}""").tools
        assertEquals(listOf("a" to ""), tools.map { it.name to it.annotations.title })
        val server = VisorJson.decodeFromString<InitializeResult>("""{"protocolVersion":"1","serverInfo":"x"}""")
        assertEquals("1" to "", server.protocolVersion to server.serverInfo.name)
    }

    @Test fun `errors, in the answer or in the status`() {
        val answers = LinkedBlockingQueue<(Request) -> Reply>()
        val s = mcp { r, _ -> answers.poll()!!(r) }
        val c = Seams.mcp(s.url, scope)
        fun error(error: String) = run { answers += { r -> Reply(body = """{"jsonrpc":"2.0","id":${id(r)},"error":$error}""") }; failure { Seams.call(c, "t", "{}").text } }
        assertEquals("Error: Unknown tool", error("""{"code":-32602,"message":"Unknown tool","data":{}}"""))
        assertEquals("Error: error -32603", error("""{"code":-32603,"message":null}"""))
        assertEquals("Error: error 12", error("""{"code":"12"}"""))
        assertEquals("Error: flat", error("\"flat\""))
        // A connection that failed is not asked again, and a new one starts with a handshake: ours is kept open here.
        fun status(code: Int, body: String) = run { answers += { _ -> Reply(code, body) }; failure { Seams.call(Seams.mcp(s.url, scope), "t", "{}") } }
        assertEquals("! PROTOCOL: HTTP 500: broken", status(500, """{"error":{"message":"broken"}}"""))
        assertEquals("! UNAUTHORIZED: HTTP 401: The token ran out", status(401, """{"error":"invalid_token","error_description":"The token ran out"}"""))
        assertEquals("! FORBIDDEN: HTTP 403: nope", status(403, """{"error":"nope"}"""))
        assertEquals("! PROTOCOL: HTTP 500: plain words", status(500, "plain words"))
        assertEquals("! PROTOCOL: HTTP 500: {\"a\":1}", status(500, """{"a":1}"""))
        assertEquals("! PROTOCOL: HTTP 500", status(500, "<html>"))
        assertEquals("! PROTOCOL: HTTP 500", status(500, ""))
        assertEquals("! PROTOCOL: HTTP 500: {\"message\":null}", status(500, """{"error":{"message":null}}"""))
        for (bad in listOf("", "{", "null", "[]", """{"id":99,"result":{}}""", """{"id":null,"result":{}}""")) assertEquals(bad, "! PROTOCOL: the server ended its answer without a result", status(200, bad))
        // An id that came back as text is still ours.
        answers += { r -> Reply(body = """{"id":"${id(r)}","result":{"content":[{"type":"text","text":"ok"}]}}""") }
        assertEquals("ok", failure { Seams.call(c, "t", "{}").text })
    }

    @Test fun `an event stream - the server's own messages are answered on the way`() {
        val heard = Collections.synchronizedList(ArrayList<String>())
        val s = mcp { r, m ->
            if (m != "tools/call") Reply(202, "") else LocalServer.events(
                """{"jsonrpc":"2.0","method":"notifications/message","params":{"level":"info","data":{"u":"a/b"}}}""", "not json",
                """{"jsonrpc":"2.0","id":"p1","method":"ping"}""", """{"jsonrpc":"2.0","id":7,"method":"sampling/createMessage","params":{}}""",
                """{"jsonrpc":"2.0","id":${id(r)},"result":{"content":[{"type":"text","text":"ok"}]}}""",
            )
        }
        val c = Seams.mcp(s.url, scope, heard = heard)
        assertEquals("ok", runBlocking { Seams.call(c, "t", "{}") }.text)
        // The connection and its handler are done by now: the answers have gone.
        val answers = s.requests.filter { it.body.startsWith("{") && method(it) == null }.map { it.body }
        Golden.same("""[{"jsonrpc":"2.0","id":"p1","result":{}},{"jsonrpc":"2.0","id":7,"error":{"code":-32601,"message":"Visor does not offer sampling/createMessage"}}]""", answers.toString())
        Golden.same("""[{"jsonrpc":"2.0","method":"notifications/message","params":{"level":"info","data":{"u":"a/b"}}}]""", heard.toString())
    }

    @Test fun `the older transport - everything comes back on one stream`() {
        val out = LinkedBlockingQueue<String>()
        val s = serve { r ->
            if (r.method == "GET") return@serve Reply(type = "text/event-stream", stream = { o ->
                fun say(e: String) { o.write(e.toByteArray()); o.flush() }
                say("event: endpoint\ndata: /messages?id=1\n\n")
                while (true) say("data: ${out.poll(20, TimeUnit.SECONDS) ?: break}\n\n")
            })
            when (method(r)) {
                "initialize" -> out += result(r, hello).body.replace("\n", "")
                "tools/list" -> { out += """[{"method":"notifications/tools/list_changed"},{"id":999,"result":{}}]"""; out += """{"id":"${id(r)}","result":{"tools":[{"name":"t"}]}}""" }
            }
            Reply(202, "")
        }
        val c = Seams.mcp(s.url + "/sse", scope)
        assertEquals(listOf("t"), runBlocking { c.tools() }.map { it.name })
        assertEquals(Transport.SSE, c.info!!.transport)
        Golden.check("mcp/sse", "[" + s.requests.filter { it.method == "POST" }.joinToString(",") { it.body } + "]")
        assertEquals(setOf("/messages?id=1"), s.requests.filter { it.method == "POST" }.map { it.path }.toSet())
        c.close()
        out += "end"
    }

    // --- The hub -------------------------------------------------------------

    private fun hub(url: String, name: String = "My Home/1"): Pair<DefaultMcpServerRepository, DefaultMcpRepository> {
        val store = DefaultMcpServerRepository(OwnDisk().stores)
        store.add(McpServer(id = "srv", name = name, url = url))
        return store to DefaultMcpRepository(context, store, FakeHttp.client, testScopes())
    }

    @Test fun `the tools of a server as the model gets them, and a call with the photo`() {
        val s = mcp { r, m ->
            if (m == "tools/list") result(r, """{"tools":[{"name":"addPhoto","description":"Adds.","inputSchema":{"type":"object","properties":{"image":{"type":"string"}}}},{"name":"get_state"}]}""")
            else LocalServer.events("""{"method":"notifications/message","params":{"level":null,"data":{"u":"a/b","n":1.0}}}""", """{"id":${id(r)},"result":{"content":[{"type":"text","text":"added"}]}}""")
        }
        val (_, hub) = hub(s.url)
        val notes = Collections.synchronizedList(ArrayList<String>())
        scope.launch { hub.notes.collect { notes += it } }
        awaitTrue("the listener") { (Private.get(hub, "_notes") as MutableSharedFlow<*>).subscriptionCount.value > 0 }
        awaitTrue("the tools") { hub.status.value["srv"]?.phase == McpStatus.Phase.READY }
        val box = runBlocking { hub.toolbox() }
        assertEquals(listOf("my_home_1__addPhoto", "my_home_1__get_state"), box.tools.map { it.name })
        assertTrue(box.prompt.endsWith(" Notes from My Home/1: Be \"nice\"."))
        val (result, action) = runBlocking { Seams.call(hub, box.tools[0], """{"image":"visor:photo","deep":{"l":["visor:photo-url",1,null,true]},"n":2.0,"title":" ","yes":true}""", JPEG) }
        assertEquals("added", result.text)
        assertEquals("Add photo · visor:photo, 2, true", action!!.what)
        assertNull(runBlocking { Seams.call(hub, box.tools[1], "{}") }.second)
        val call = s.requests.first { method(it) == "tools/call" }
        Golden.same("""{"name":"addPhoto","arguments":{"image":"/9j/AQID","deep":{"l":["data:image/jpeg;base64,/9j/AQID",1,null,true]},"n":2,"title":" ","yes":true}}""", obj(call)["params"].toString())
        // The log shows what the server sent.
        awaitTrue("the server's note in $notes") { "My Home/1 says (): {\"u\":\"a/b\",\"n\":1.0}" in notes }
    }

    @Test fun `a server's tools go to the model with their schema`() {
        val s = mcp { r, _ -> result(r, """{"tools":[{"name":"do it","title":"Do","description":"Does.","inputSchema":{"${'$'}schema":"https://json-schema.org/x","type":"object","properties":{"b":{"type":["number","null"],"minimum":0.0},"a":{"const":"x/y"}},"required":["b"],"additionalProperties":false}}]}""") }
        FakeHttp.ok("""{"content":[{"type":"text","text":"ok"}]}""", """{"choices":[{"message":{"content":"ok"}}]}""", """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}""")
        val r = BrainRig { copy(apiKey = "k") }
        r.servers.add(McpServer(id = "srv", name = "Home", url = s.url))
        r.ask(image = JPEG)
        r.store.update { it.copy(provider = Provider.GROQ, apiKey = "k") }
        r.ask()
        r.store.update { it.copy(provider = Provider.GEMINI, apiKey = "k", webSearch = true) }
        r.ask()
        fun find(json: JsonElement): JsonObject? = when (json) {
            is JsonObject -> json.takeIf { it["name"] == JsonPrimitive("home__do_it") } ?: json.values.firstNotNullOfOrNull(::find)
            is JsonArray -> json.firstNotNullOfOrNull(::find)
            else -> null
        }
        Golden.check("mcp/tool-for-models", JsonArray(FakeHttp.requests.map { find(Golden.parse(it.body))!! }))
    }

    // --- Signing in ----------------------------------------------------------

    private val oauth = OAuth(OkHttpClient())

    @Test fun `where to sign in`() {
        val docs = HashMap<String, String>()
        val s = serve { r -> docs[r.path]?.let { Reply(body = it) } ?: Reply(404, "{}") }
        fun found(challenge: String? = null) = runBlocking { oauth.discover("${s.url}/mcp".toHttpUrl(), challenge) }?.toString()?.replace(s.url, "<s>")
        assertNull(found())
        docs["/.well-known/oauth-protected-resource"] = """{"resource":"${s.url}\/mcp","authorization_servers":["${s.url}/as"],"scopes_supported":["a","b"]}"""
        docs["/as/.well-known/openid-configuration"] = """{"issuer":"${s.url}/issuer","authorization_endpoint":"${s.url}/auth","token_endpoint":"${s.url}/token","registration_endpoint":null,"x":1}"""
        assertEquals("AuthServer(issuer=<s>/issuer, authorizationEndpoint=<s>/auth, tokenEndpoint=<s>/token, registrationEndpoint=, scope=a b, resource=<s>/mcp)", found())
        assertEquals("AuthServer(issuer=<s>/issuer, authorizationEndpoint=<s>/auth, tokenEndpoint=<s>/token, registrationEndpoint=, scope=c, resource=<s>/mcp)", found("Bearer scope=\"c\""))
        // Nothing useful about the resource: the server itself.
        docs.clear()
        docs["/.well-known/oauth-protected-resource/mcp"] = """{"authorization_servers":null,"resource":null}"""
        docs["/.well-known/oauth-authorization-server"] = """{"authorization_endpoint":"a","token_endpoint":"t","registration_endpoint":"r"}"""
        assertEquals("AuthServer(issuer=<s>, authorizationEndpoint=a, tokenEndpoint=t, registrationEndpoint=r, scope=, resource=<s>/mcp)", found())
        docs["/.well-known/oauth-authorization-server"] = """{"authorization_endpoint":"a","token_endpoint":null}"""
        assertNull(found())
        for (bad in listOf("[]", "<html>", "")) { docs["/.well-known/oauth-authorization-server"] = bad; assertNull(bad, found()) }
    }

    @Test fun `registering Visor, strictly and then loosely`() {
        val answers = LinkedBlockingQueue<Reply>()
        val s = serve { answers.poll()!! }
        val at = AuthServer("i", "a", "t", s.url + "/register", "x y", "res")
        fun register(vararg reply: Reply) = run { answers.clear(); answers += reply; failure { oauth.register(at, "com.macedonga.visor:/oauth") } }
        answers += listOf(Reply(400, """{"error":"invalid_client_metadata"}"""), Reply(201, """{"client_id":"c/1","client_secret":"s","token_endpoint_auth_method":null,"client_id_issued_at":1}"""))
        val g = runBlocking { oauth.register(at, "com.macedonga.visor:/oauth") }
        Golden.check("mcp/grant-registered", Seams.server(McpServer(id = "i", name = "n", url = "u", oauth = g))) { Golden.hide(it, "registrationEndpoint", Regex("http://127.0.0.1:\\d+/register")) }
        Golden.check("mcp/register", "[" + s.requests.joinToString(",") { it.body } + "]")
        assertEquals("none", runBlocking { answers += Reply(200, """{"client_id":5,"client_secret":null}"""); oauth.register(at, "r") }.tokenAuth)
        assertEquals("! UNAUTHORIZED: the server would not register Visor: HTTP 500", register(Reply(500, ""), Reply(500, "")))
        assertEquals("! UNAUTHORIZED: the server would not register Visor: too many", register(Reply(429, "{}"), Reply(429, """{"error":"x","error_description":"too many"}""")))
        assertEquals("! UNAUTHORIZED: the server would not register Visor: HTTP 200", register(Reply(200, """{"client_id":null}"""), Reply(200, "[]")))
        answers.clear()
        answers += Reply(400, """{"error":"invalid_redirect_uri","error_description":null}""")
        assertEquals("redirect refused", runBlocking { runCatching { oauth.register(at, "r") }.exceptionOrNull() as RedirectRefused }.message)
    }

    @Test fun `tokens, new and renewed`() {
        val answers = LinkedBlockingQueue<Reply>()
        val s = serve { answers.poll()!! }
        val g = OAuthGrant("i", "a", s.url + "/token", clientId = "c", resource = "res", refreshToken = "old")
        fun life(g: OAuthGrant) = "${g.accessToken} ${g.refreshToken} ${g.lifeMs} " + if (g.expiresAt == 0L) "0" else ((g.expiresAt - System.currentTimeMillis() + 5_000) / 10_000).toString()
        answers += Reply(200, """{"access_token":"at\/1","token_type":"Bearer","expires_in":3600,"refresh_token":"rt","scope":null}""")
        assertEquals("at/1 rt 3600000 360", life(runBlocking { oauth.exchange(g, "code", "verifier") }))
        assertEquals("grant_type=authorization_code&code=code&redirect_uri=&code_verifier=verifier&resource=res&client_id=c", s.requests[0].body)
        answers += Reply(200, """{"access_token":"at2","expires_in":"60","refresh_token":null}""")
        assertEquals("at2 old 60000 6", life(runBlocking { oauth.refresh(g) }))
        answers += Reply(200, """{"access_token":12}""")
        assertEquals("12 old 0 0", life(runBlocking { oauth.refresh(g) }))
        fun refused(code: Int, body: String) = run { answers += Reply(code, body); failure { oauth.refresh(g) } }
        assertEquals("! UNAUTHORIZED: sign-in refused: gone", refused(400, """{"error":"invalid_grant","error_description":"gone"}"""))
        assertEquals("! UNAUTHORIZED: sign-in refused: invalid_grant", refused(400, """{"error":"invalid_grant","error_description":null}"""))
        assertEquals("! UNAUTHORIZED: sign-in refused: HTTP 200", refused(200, """{"access_token":null}"""))
        assertEquals("! UNAUTHORIZED: sign-in refused: HTTP 502", refused(502, "<html>"))
    }

    // --- The list ------------------------------------------------------------

    private val full = McpServer(
        id = "1", name = "Casa \"mia\" / è", url = "https://h.test/mcp", enabled = false, auth = AuthKind.OAUTH, secret = "s/1", header = "X-Key", off = setOf("a", "z"), transport = Transport.SSE,
        clientId = "c", clientSecret = "cs", redirect = "http://127.0.0.1:47219/callback",
        oauth = OAuthGrant("i", "a", "t", "r", "ci", "cs", "client_secret_post", "ru", "s1 s2", "res", true, "at", "rt", 1_800_000_000_000, 3_600_000),
    )

    @Test fun `the list as kept, and read back`() {
        val disk = OwnDisk()
        val store = DefaultMcpServerRepository(disk.stores)
        store.add(full)
        store.add(McpServer(id = "2", name = "Plain", url = "http://10.0.0.2"))
        Golden.check("mcp/servers", disk.saved(Shelf.SECRETS, "mcp"))
        val again = DefaultMcpServerRepository(disk.reopen())
        assertEquals(store.servers.value, again.servers.value)
        assertEquals(full, again.get("1"))
    }

    @Test fun `the list from an older version, and damaged`() {
        val disk = OwnDisk()
        fun read(json: String) = DefaultMcpServerRepository(disk.leave(Shelf.SECRETS, "mcp", json)).servers.value
        assertEquals(listOf(McpServer(id = "1", name = "", url = "u")), read("""[{"id":"1","url":"u"}]"""))
        // One that cannot be read is left out, the others stay; numbers do for strings.
        assertEquals(
            listOf(McpServer(id = "2", name = "5", url = "u", enabled = false, off = setOf("a", "3"), oauth = OAuthGrant("i", "a", "t", expiresAt = 12))),
            read("""[{"id":"1"},"x",null,{"url":"u"},{"id":2,"url":"u","name":5,"enabled":"false","auth":"NEW","transport":7,"off":["a",3],"oauth":{"issuer":"i","authorizationEndpoint":"a","tokenEndpoint":"t","expiresAt":"12","new":1}}]"""),
        )
        assertEquals(listOf(McpServer(id = "1", name = "", url = "u")), read("""[{"id":"1","url":"u","off":null,"oauth":null,"auth":null}]"""))
        for (bad in listOf("null", "\"\"", "{}")) assertEquals(bad, emptyList<McpServer>(), read(bad))
    }

    @Test fun `nulls in the list are as if left out`() {
        val s = Seams.server("""{"id":"1","name":null,"url":"u","secret":null,"header":null,"off":null}""")
        assertEquals(McpServer(id = "1", name = "", url = "u"), s)
        assertFalse(Seams.grant("""{"issuer":"i","authorizationEndpoint":"a","tokenEndpoint":"t","accessToken":null}""").signedIn)
    }
}
