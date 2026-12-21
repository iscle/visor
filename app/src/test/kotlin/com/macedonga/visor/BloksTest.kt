package com.macedonga.visor

import com.macedonga.visor.domain.login.HttpReply
import com.macedonga.visor.domain.login.bloks.BloksClient
import com.macedonga.visor.domain.login.bloks.BloksSession
import com.macedonga.visor.domain.login.bloks.BloksSession.Outcome
import com.macedonga.visor.domain.login.bloks.Box
import com.macedonga.visor.domain.login.bloks.Text
import com.macedonga.visor.domain.login.bloks.Ui
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Meta's login scripts, run by the app's own interpreter against a server that is this file. `~` stands for `bk.action.` in them. */
class BloksTest {
    private val asked = Collections.synchronizedList(ArrayList<Pair<String, String>>())
    private val logged = Collections.synchronizedList(ArrayList<String>())
    private val states = LinkedBlockingQueue<BloksSession.State>()
    private val outcome = CompletableFuture<Outcome>()
    private val screens = HashMap<String, String>()
    private lateinit var session: BloksSession

    @After fun close() = session.close()

    // ---- The server ----

    private fun obj(vararg e: Pair<String, JsonElement?>) = JsonObject(e.mapNotNull { (k, v) -> v?.let { k to it } }.toMap())
    private fun str(s: String) = JsonPrimitive(s)
    private fun node(type: Int, vararg attrs: Pair<Int, JsonElement>) = obj(type.toChar().toString() to JsonObject(attrs.associate { (k, v) -> k.toString() to v }))
    private fun text(id: String, text: String = id) = node(13335, 33 to str(id), 41 to str(text))
    private fun box(id: String, vararg kids: JsonElement) = node(13320, 33 to str(id), 32 to JsonArray(kids.toList()))
    private fun screenOf(vararg kids: JsonElement) = node(14093, 36 to box("box", *kids))
    private fun script(s: String) = str(s.trimIndent().replace("~", "bk.action."))

    private fun payload(tree: JsonElement? = null, action: String? = null, vararg more: Pair<String, JsonElement>) =
        obj("layout" to obj("bloks_payload" to obj("tree" to tree, "action" to action?.let(::script), *more)))

    private val log = obj("id" to str("log"), "type" to str("ls"), "data" to obj("initial" to str("")))

    /** Opens a login whose first screen is "home": texts a to d in a box, and [action] run on it. */
    private fun home(action: String, vararg more: Pair<String, JsonElement>, tree: JsonElement = screenOf(text("a"), text("b"), text("c"), text("d"))) {
        screens["home"] = payload(tree, action, "data" to JsonArray(listOf(log)), *more).toString()
        session = BloksSession(BloksClient("made-up", "en_US", "16", 36, { _, headers, body ->
            val name = headers.getValue("X-FB-Friendly-Name").substringAfter('-')
            asked += name to body.decodeToString().split('&').first { it.startsWith("variables=") }.let { URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val answer = if (name == BloksSession.START) {
                val first = payload(null, """(~bloks.OpenScreen "home" (~map.Make (~array.Make "params" "other") (~array.Make "kept" "dropped")))""")
                obj("bloks_action" to obj("action" to obj("action_bundle" to obj("bloks_bundle_action" to str(first.toString())))))
            } else {
                obj("bloks_app" to obj("bloks_bundle" to obj("bloks_bundle_tree" to str(screens.getValue(name)))))
            }
            HttpReply(200, obj("data" to answer).toString().toByteArray())
        }), "device", darkMode = true, log = { logged += it }, scriptDispatcher = Dispatchers.Default, networkDispatcher = Dispatchers.IO)
        session.onState = { states += it }
        session.onOutcome = { outcome.complete(it) }
        session.start("https://example.com/authorize")
    }

    private fun state(what: String, met: (BloksSession.State) -> Boolean): BloksSession.State {
        val end = System.nanoTime() + 10_000_000_000
        while (true) {
            val s = states.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS) ?: throw AssertionError("never came: $what; log: $logged")
            if (met(s)) return s
        }
    }

    private fun shown() = state("the screen") { it.depth == 1 && !it.busy }
    private fun toast(what: String = "the toast") = state(what) { it.toast != null }.toast
    private fun texts(ui: Ui?): List<String> = when (ui) {
        is Text -> listOf(ui.text)
        is Box -> ui.children.flatMap(::texts)
        else -> emptyList()
    }

    // ---- Trees ----

    private val new = """(~array.Make (~tree.Make 13335 33 "x" 41 "x") (~tree.Make 13335 33 "y" 41 "y"))"""

    @Test fun `each tree edit puts the new children where it says`() {
        val cases = listOf(
            """(~bloks.AppendChildren "box" $new)""" to "a b c d x y",
            """(~bloks.PrependChildren "box" $new)""" to "x y a b c d",
            """(~bloks.ReplaceChildren "box" $new)""" to "x y",
            """(~bloks.ReplaceEmbeddedChildren "box" $new)""" to "x y",
            """(~bloks.ReplaceChild null $new "b")""" to "a x y c d",
            """(~bloks.ReplaceChildrenAfter null $new "b")""" to "a b x y",
            """(~bloks.InsertChildrenAfter null $new "b")""" to "a b x y c d",
            """(~bloks.InsertChildrenBefore null $new "b")""" to "a x y b c d",
            """(~bloks.RemoveChild null "b")""" to "a c d",
            """(~bloks.RemoveChildrenBetween (~bloks.Find "box") "a" "d")""" to "a d",
            """(~bloks.RemoveChildrenBetween (~bloks.Find "box") "d" "a")""" to "a b c d",
            """(~bloks.ReplaceChild null $new "nobody")""" to "a b c d",
            """(~bloks.AppendChildren "nobody" $new)""" to "a b c d",
            // Edits build on each other: the second finds what the first put in.
            """(~core.TakeLast (~bloks.AppendChildren "box" $new) (~bloks.RemoveChild null "x"))""" to "a b c d y",
            """(~component.SetAttr (~bloks.Find "a") ")" "A")""" to "A b c d",
        )
        for ((action, expected) in cases) {
            states.clear()
            home(action)
            assertEquals(action, expected, texts(shown().ui).joinToString(" "))
            session.close()
        }
    }

    @Test fun `a child is found by its place and its id`() {
        home(
            """(~io.Toast (~string.Concat (~string.Concat (~string.ValueOfNumber (~bloks.IndexOfChild (~bloks.Find "box") "c")) (~string.ValueOfNumber (~bloks.IndexOfChild (~bloks.Find "box") "z")))
            (~text.GetText (~bloks.ChildAtIndex (~bloks.Find "box") 3))))""",
        )
        assertEquals("2-1d", toast())
    }

    @Test fun `a child past the end stops the script, and says so`() {
        home("""(~core.TakeLast (~bloks.ChildAtIndex (~bloks.Find "box") 4) (~io.Toast "after"))""")
        assertEquals(null, shown().toast)
        assertTrue("$logged", "script failed: child index 4 out of 4" in logged)
    }

    // ---- Toasts, payloads and values ----

    private fun embedded(id: String, payload: JsonObject) = "embedded_payloads" to JsonArray(listOf(obj("id" to str(id), "payload" to payload)))

    @Test fun `a toast says its text, for as long as its kind shows`() {
        home("""(~io.Toast "Hello")""")
        assertEquals(Triple("Hello", 3500L, 1), state("the toast") { it.toast != null }.run { Triple(toast, toastMillis, toastCount) })
    }

    @Test fun `an embedded toast is read as it would be drawn, and an empty one is none`() {
        home(
            """(~core.TakeLast (~toast.ShowToastV2 (~bloks.GetPayload "saved" null) (~tree.Make 1 35 1500)) (~io.Toast " "))""",
            embedded("saved", payload(box("t", text("1", "Saved to"), text("2", "Meta")))),
        )
        assertEquals(Triple("Saved to Meta", 1500L, 1), state("the toast") { it.toast != null }.run { Triple(toast, toastMillis, toastCount) })
    }

    @Test fun `values run once, constants and templates are found by name`() {
        home(
            """(~core.TakeLast (~bloks.GetValue "v") (~bloks.GetValue "v")
            (~bloks.AppendChildren "box" (~array.Make (~template.Make "t" (~map.Make (~array.Make "who") (~array.Make "Ada")) "1")))
            (~io.Toast (~string.Concat (~const.Get "c") (~bloks.GetVariable2 "log"))))""",
            "values" to JsonArray(listOf(obj("id" to str("v"), "expression" to script("""(~bloks.WriteLocalState "log" (~string.Concat (~bloks.GetVariable2 "log") "ran"))""")))),
            "ct" to obj("c" to str("const ")),
            "templates" to obj("t" to node(13335, 135 to JsonArray(listOf(str(")"), str("\t(bk.action.core.GetTemplateArg \"who\")"))))),
        )
        val s = state("the toast") { it.toast != null }
        assertEquals("const ran", s.toast)
        assertEquals(listOf("a", "b", "c", "d", "Ada"), texts(s.ui))
    }

    @Test fun `a payload that is not there stops the script`() {
        home("""(~bloks.GetPayload "nope" null)""")
        shown()
        assertTrue("$logged", "script failed: no embedded payload nope" in logged)
    }

    // ---- Timers and animations ----

    private fun add(what: String) = """(~bloks.WriteLocalState "log" (~string.Concat (~bloks.GetVariable2 "log") $what))"""

    @Test fun `a timer ticks with its id until it is cancelled`() {
        home(
            """(~timer.Start null 1 true (~core.FuncConst (~core.TakeLast ${add("(~core.GetArg 0)")}
            (~core.If (~js.syntax.StrictEqual (~bloks.GetVariable2 "log") "ttt") (~core.TakeLast (~timer.Cancel "t") (~io.Toast (~bloks.GetVariable2 "log")))))) "t")""",
        )
        assertEquals("ttt", toast())
    }

    @Test fun `a timer that does not repeat ticks once`() {
        home(
            """(~core.TakeLast (~timer.Start null 1 false (~core.FuncConst (~core.TakeLast ${add("\"t\"")}
            (~core.Delay 60 (~core.FuncConst (~io.Toast (~bloks.GetVariable2 "log")))))) "t"))""",
        )
        assertEquals("t", toast())
    }

    @Test fun `an animation is at its end at once, and tells its listeners`() {
        home(
            """(~core.TakeLast
            (~animated.Start (~animated.Create (~core.FuncConst ${add("(~string.ValueOfNumber (~animated.GetCurrentValue (~core.GetArg 0)))")}) (~core.FuncConst ${add("(~core.If (~core.GetArg 1) \" cancelled\" \" ended\")")}) 0 7 1.0))
            (~animated.Build (~animated.Create null (~core.FuncConst ${add("\" token\"")}) 0 1 1.0) "k")
            (~animated.StartToken "k") (~animated.StartToken "k")
            (~io.Toast (~bloks.GetVariable2 "log")))""",
        )
        assertEquals("7 ended token", toast())
    }

    @Test fun `a linear animation given a new end runs to that too`() {
        home(
            """(~core.TakeLast (~bloks.WriteLocalState "an" (~animation.linear.CreateAnimation null
            (~core.FuncConst ${add("(~string.Concat \" \" (~string.ValueOfNumber (~animation.linear.GetCurrentValue (~core.GetArg 0))))")}) 0 1 1.0))
            (~animation.linear.Start (~bloks.GetVariable2 "an")) (~animation.linear.Start (~bloks.GetVariable2 "an"))
            (~animation.linear.SetNewEndValue (~bloks.GetVariable2 "an") 2)
            (~io.Toast (~bloks.GetVariable2 "log")))""",
        )
        assertEquals(" 1 2", toast())
    }

    // ---- Screens and how it ends ----

    private fun params(name: String) = asked.last { it.first == name }.second.let { Json.parseToJsonElement(it).jsonObject["params"]!!.jsonObject["params"]!!.jsonPrimitive.content }

    @Test fun `a legacy screen is asked with its params entry only, and closed by name`() {
        screens["next"] = payload(screenOf(text("n")), """(~bloks.OpenScreen "last" null)""").toString()
        screens["last"] = payload(screenOf(text("l")), """(~bloks.CloseScreenV2 (~tree.Make 1 35 "stop"))""").toString()
        home("""(~bloks.OpenFullScreenV2 (~tree.Make 1 35 "next" 40 "stop") (~map.Make (~array.Make "params") (~array.Make 5)))""")
        state("the third screen asked for") { it.depth == 2 }
        // Back to the one under the named screen.
        assertEquals(listOf("a", "b", "c", "d"), texts(shown().ui))
        assertEquals("""{"params":"kept"}""", params("home"))
        assertEquals("""{"params":"5"}""", params("next"))
        assertEquals("{}", params("last"))
    }

    @Test fun `back is the screen's own when it set one, and otherwise ends the login with the last screen`() {
        home("""(~cds.UpdateBackButtonOverride (~core.FuncConst (~core.TakeLast (~cds.UpdateBackButtonOverride null) (~io.Toast "stay"))))""")
        shown()
        session.back()
        assertEquals("stay", toast())
        session.back()
        assertSame(Outcome.Cancelled, outcome.get(10, TimeUnit.SECONDS))
    }

    @Test fun `the login ends with a code or a token, once`() {
        home("""(~core.TakeLast (bk.mt.action.DeliverOidcAuthCode "made-up-code") (bk.fx.action.CompleteMetaLogin "late"))""")
        assertEquals("made-up-code", (outcome.get(10, TimeUnit.SECONDS) as Outcome.Code).code)
    }

    @Test fun `an action Visor does not answer is skipped`() {
        home("""(~core.TakeLast (bk.callbacks.ComponentOnClick) (~io.Toast "on"))""")
        assertEquals("on", toast())
        assertTrue("$logged", "unsupported bk.callbacks.ComponentOnClick, skipped" in logged)
    }
}
