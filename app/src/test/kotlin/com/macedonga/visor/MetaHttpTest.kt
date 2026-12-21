package com.macedonga.visor

import com.macedonga.visor.data.identity.pyUrlencode
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.data.identity.token.TokenError
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Meta's calls go out on the graph's one client, from a graph made again too, as the Meta app sends them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MetaHttpTest {
    @Before fun keys() = FakeKeystore.install()

    @After fun tearDown() = FakeHttp.stop()

    @Test fun `a form is Python's urlencode, in order`() =
        assertEquals("k+y=a%2Fb+c~%C3%A9&z=&_.-=%26%3D", linkedMapOf("k y" to "a/b c~é", "z" to "", "_.-" to "&=").pyUrlencode())

    @Test fun `a query goes out on the client of the graph that asks it`() {
        val before = graph().httpClient()
        AppDisk.reopen()
        assertNotSame("a new graph, a new client", before, graph().httpClient())
        FakeHttp.ok("""{"data":{"ok":true}}""")
        val (status, json) = runBlocking { graph().metaGraph().query(Token("t"), "Name", "123", buildJsonObject { put("a", 1) }, locale = null) }
        assertEquals(200 to """{"data":{"ok":true}}""", status to json.toString())
        val sent = FakeHttp.requests.single()
        assertEquals("POST https://ar-genai.graph.meta.com/graphql", sent.toString())
        assertEquals("OAuth t", sent.header("Authorization"))
        assertEquals(
            "fb_api_req_friendly_name=Name&client_doc_id=123&variables=%7B%22a%22%3A1%7D&method=post&pretty=false&format=json",
            sent.body,
        )
    }

    @Test fun `Meta out of reach says so`() {
        FakeHttp.stop()
        val error = runCatching { runBlocking { graph().metaGraph().query(Token("t"), "Name", "1", buildJsonObject {}) } }.exceptionOrNull()
        assertTrue("$error", error is TokenError && error.unreachable)
    }
}
