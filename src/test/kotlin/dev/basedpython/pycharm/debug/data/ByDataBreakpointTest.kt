package dev.basedpython.pycharm.debug.data

import com.intellij.platform.dap.DapDebugSession
import com.intellij.platform.dap.DapSessionContext
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.breakpoints.XBreakpoint
import com.jetbrains.dap.protocol.FrameId
import dev.basedpython.pycharm.debug.Answer
import dev.basedpython.pycharm.debug.sessionContext
import dev.basedpython.pycharm.debug.withFakeAdapter
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/**
 * Data breakpoints across the platform's real DAP client, against an adapter answering with what bpd
 * 6cbd61f answered for `watched.py` — a global `count` that `bump` increments, and `main`'s local
 * `local` — captured off the wire.
 */
class ByDataBreakpointTest {

    private companion object {
        const val PLACE = """{"accessTypes": ["write"], "canPersist": false, "dataId": "place-1", "description": "`count` in the globals of module `__main__`"}"""
        const val LOCAL = """{"dataId": null, "description": "`local` is a local variable of a function, and since PEP 667 a function's locals are slots of its frame rather than keys of a dict — cpython can watch a dict and nothing else. watch a global, an attribute or a dict entry instead"}"""
        const val VERDICTS = """{"breakpoints": [{"id": 2, "message": "watching `count` in the globals of module `__main__` for a write", "verified": true}, {"id": 3, "message": "this program has no place named `place-999`. a place is named by asking about a variable or an expression of a stopped program, and its name lasts until a set of data breakpoints leaves it out or its dict is freed", "reason": "failed", "verified": false}]}"""
        const val HIT_CONDITION = "this client sent a `hitCondition`. DAP carries one as a string whose meaning is a per-client convention — `>5`, `=5`, `%5` and a bare `5` are read differently by different debuggers — so bpd does not advertise the capability and will not guess which was meant"

        /** What bpd says of a data breakpoint whose dict was freed (`rendered_watch`, an unbound place). */
        const val FREED = """{"reason": "changed", "breakpoint": {"id": 2, "verified": false, "message": "the dict `count` was in was freed", "reason": "failed"}}"""
    }

    private fun body(json: String) = Answer.Body(Json.parseToJsonElement(json))

    /**
     * bpd lists a scope's variables with no `evaluateName` (6cbd61f: `global 5 [('__name__', None), …]`),
     * and answers for one by its container; a step opened down from the scope is found again by name.
     */
    @Test
    fun `a listed variable is asked about by the container it was listed in`() {
        val scopes = """{"scopes": [{"name": "locals", "variablesReference": 4, "expensive": false}, {"name": "global", "variablesReference": 5, "expensive": false}]}"""
        val globals = """{"variables": [{"name": "box", "value": "Box()", "variablesReference": 9}, {"name": "count", "value": "1", "variablesReference": 0}]}"""
        val (watchable, asked) = withFakeAdapter({
            when (it.command) {
                "scopes" -> body(scopes)
                "variables" -> body(globals)
                else -> body(PLACE)
            }
        }) { session, adapter ->
            ByDataBreakpointRequests.info(session.server, FrameId(7), ByDataBreakpointRequests.Target.Listed(listOf("global", "box", "size"))) to
                adapter.received.toList()
        }
        assertEquals(ByDataBreakpointRequests.Watchable.Place("place-1", "`count` in the globals of module `__main__`"), watchable)
        assertEquals(listOf("scopes", "variables", "dataBreakpointInfo"), asked.map { it.command })
        assertEquals(5, asked[1].arguments!!.getValue("variablesReference").jsonPrimitive.int, "the scope by its name")
        val info = asked[2].arguments!!
        assertEquals(9, info.getValue("variablesReference").jsonPrimitive.int, "the container the path opened")
        assertEquals("size", info.getValue("name").jsonPrimitive.content)
        assertNull(info["frameId"])
    }

    @Test
    fun `a step no longer there is said, without asking bpd about a guess`() {
        val (watchable, asked) = withFakeAdapter({
            if (it.command == "scopes") body("""{"scopes": [{"name": "global", "variablesReference": 5, "expensive": false}]}""") else body("""{"variables": []}""")
        }) { session, adapter ->
            ByDataBreakpointRequests.info(session.server, FrameId(7), ByDataBreakpointRequests.Target.Listed(listOf("global", "box", "size"))) to
                adapter.received.map { it.command }
        }
        assertEquals(true, watchable is ByDataBreakpointRequests.Watchable.Refused)
        assertEquals(listOf("scopes", "variables"), asked)
    }

    @Test
    fun `a global is a place bpd names, asked by the expression in the frame`() {
        val (watchable, asked) = withFakeAdapter({ body(PLACE) }) { session, adapter ->
            ByDataBreakpointRequests.info(session.server, FrameId(7), ByDataBreakpointRequests.Target.Expression("count")) to adapter.received.single()
        }
        assertEquals(ByDataBreakpointRequests.Watchable.Place("place-1", "`count` in the globals of module `__main__`"), watchable)
        assertEquals("dataBreakpointInfo", asked.command)
        val arguments = checkNotNull(asked.arguments)
        assertEquals("count", arguments.getValue("name").jsonPrimitive.content)
        assertEquals(7, arguments.getValue("frameId").jsonPrimitive.int)
        assertNull(arguments["variablesReference"], "the platform's variables keep no container reference to send")
    }

    /** DAP's own shape for "nothing can be watched": a null `dataId`, and the reason as its description. */
    @Test
    fun `a local is refused with bpd's reason`() {
        val watchable = withFakeAdapter({ body(LOCAL) }) { session, _ -> ByDataBreakpointRequests.info(session.server, FrameId(7), ByDataBreakpointRequests.Target.Expression("local")) }
        val refused = watchable as ByDataBreakpointRequests.Watchable.Refused
        assertEquals(true, refused.reason.startsWith("`local` is a local variable of a function"))
    }

    @Test
    fun `each data breakpoint watches for a write, with its condition and never a hit count`() {
        val (set, asked) = withFakeAdapter({ body(VERDICTS) }) { session, adapter ->
            val wanted = listOf(ByDataBreakpointRequests.Wanted("place-1", "count == 2"), ByDataBreakpointRequests.Wanted("place-999", null))
            ByDataBreakpointRequests.set(session.server, wanted) to adapter.received.single()
        }
        val sent = asked.arguments!!.getValue("breakpoints").jsonArray.map { it.jsonObject }
        assertEquals(listOf("write", "write"), sent.map { it.getValue("accessType").jsonPrimitive.content })
        assertEquals("count == 2", sent[0].getValue("condition").jsonPrimitive.content)
        assertEquals(listOf(null, null), sent.map { it["hitCondition"] }, "bpd refuses the whole set for a hitCondition")
        val verdicts = (set as ByDataBreakpointRequests.Set.Verdicts).verdicts
        assertEquals(listOf(2, 3), verdicts.map { it.id })
        assertEquals(listOf(true, false), verdicts.map { it.verified })
        assertEquals(true, verdicts[1].message!!.startsWith("this program has no place named `place-999`"))
    }

    @Test
    fun `a set bpd refuses whole is its sentence`() {
        val set = withFakeAdapter({ Answer.Refuse(HIT_CONDITION) }) { session, _ ->
            ByDataBreakpointRequests.set(session.server, listOf(ByDataBreakpointRequests.Wanted("place-1", null)))
        }
        assertEquals(ByDataBreakpointRequests.Set.Refused(HIT_CONDITION), set)
    }

    // the handler

    private val drawn = mutableListOf<Pair<XBreakpoint<*>, String?>>()

    private fun handler(answer: String): ByDataBreakpointHandler {
        val dapSession = proxy<DapDebugSession> { name, args ->
            if (name == "post") {
                @Suppress("UNCHECKED_CAST")
                val block = args[0] as suspend DapSessionContext.() -> Unit
                withFakeAdapter({ body(answer) }) { session, _ ->
                    coroutineScope { sessionContext(this, session.server, session.endpoint).block() }
                }
            }
            null
        }
        val session = proxy<XDebugSession> { name, args ->
            if (name == "updateBreakpointPresentation") drawn += (args[0] as XBreakpoint<*>) to (args[2] as String?)
            // a project already gone: nothing of an earlier session's is cleaned up in it
            if (name == "getProject") proxy<com.intellij.openapi.project.Project> { method, _ -> if (method == "isDisposed") true else null } else null
        }
        return ByDataBreakpointHandler(dapSession, session, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
    }

    private fun breakpoint(token: String, dataId: String, condition: String? = null): XBreakpoint<ByDataBreakpointProperties> {
        val properties = ByDataBreakpointProperties().also {
            it.dataId = dataId
            it.session = token
        }
        val expression = condition?.let { text -> proxy<XExpression> { name, _ -> if (name == "getExpression") text else null } }
        return proxy { name, _ ->
            when (name) {
                "getProperties" -> properties
                "getConditionExpression" -> expression
                else -> null
            }
        }
    }

    @Test
    fun `bpd's verdicts are drawn on the breakpoints in the order sent, and its ids name them`() {
        val handler = handler(VERDICTS)
        val first = breakpoint(handler.token, "place-1")
        val second = breakpoint(handler.token, "place-999")
        handler.registerBreakpoint(first)
        handler.registerBreakpoint(second)

        assertSame(first, handler.breakpointOf(2))
        assertSame(second, handler.breakpointOf(3))
        val last = drawn.takeLast(2)
        assertEquals(listOf(first, second), last.map { it.first })
        assertNull(last[0].second, "a place bpd watches is no error")
        assertEquals(true, last[1].second!!.startsWith("this program has no place named <code>place-999</code>"))
    }

    /** The Breakpoints dialog draws it as plain text and the gutter's tooltip escapes it, so backticks showed as backticks. */
    @Test
    fun `a data breakpoint is named in bpd's words with no backticks`() {
        val breakpoint = breakpoint("a session", "place-1")
        breakpoint.properties.description = "`timeout` in the `__dict__` of the `Config` object at 0x105ec1d30"
        assertEquals("'timeout' in the '__dict__' of the 'Config' object at 0x105ec1d30", ByDataBreakpointType().getDisplayText(breakpoint))
    }

    /** Another session's data breakpoint watches a place in another program. */
    @Test
    fun `a data breakpoint another session made is not sent`() {
        val handler = handler(VERDICTS)
        handler.registerBreakpoint(breakpoint("another session", "place-1"))
        assertEquals(emptyList<Any>(), drawn)
    }

    @Test
    fun `bpd's word that a place was freed redraws the breakpoint it names`() {
        val handler = handler(VERDICTS)
        val first = breakpoint(handler.token, "place-1")
        handler.registerBreakpoint(first)
        drawn.clear()

        handler.changed(Json.parseToJsonElement(FREED))
        assertEquals(listOf(first to "the dict <code>count</code> was in was freed"), drawn)

        drawn.clear()
        handler.changed(Json.parseToJsonElement(FREED.replace("\"id\": 2", "\"id\": 40")))
        assertEquals(emptyList<Any>(), drawn, "a line breakpoint's event is the platform's")
    }

    private inline fun <reified T> proxy(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args!![0]
                "hashCode" -> System.identityHashCode(self)
                "toString" -> T::class.java.simpleName
                else -> answer(method.name, args ?: emptyArray())
            }
        } as T
}
