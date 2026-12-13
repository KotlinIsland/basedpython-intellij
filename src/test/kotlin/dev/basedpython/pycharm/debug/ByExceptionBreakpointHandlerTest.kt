package dev.basedpython.pycharm.debug

import com.intellij.platform.dap.DapBreakpointManager
import com.intellij.platform.dap.DapDebugSession
import com.intellij.platform.dap.DapExceptionBreakpoint
import com.intellij.platform.dap.DapSessionContext
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.breakpoints.XBreakpoint
import dev.basedpython.pycharm.debug.bpd.ByDebugBackend
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/**
 * What [ByExceptionBreakpointHandler] leaves in the platform's DAP breakpoint manager as the
 * breakpoint is edited.
 *
 * The manager here keeps its exception breakpoints the way `DapBreakpointManagerImpl` does — a
 * `HashSet` it adds to and removes from, so a removal only lands on an *equal* breakpoint, and
 * equality is filter and condition. The platform unregisters an edited breakpoint after the
 * Breakpoints dialog has already written the new flags, which is what each test reproduces.
 */
class ByExceptionBreakpointHandlerTest {

    private val properties = ByExceptionBreakpointProperties()

    /** Whether *Any exception* is ticked. */
    private var enabled = true

    private val breakpoint: XBreakpoint<ByExceptionBreakpointProperties> = proxy { _, name, args ->
        when (name) {
            "getProperties" -> properties
            "isEnabled" -> enabled
            "setEnabled" -> {
                val now = args[0] as Boolean
                if (now != enabled) {
                    enabled = now
                    // XDebugSessionImpl's breakpoint listener, which hands a change to the handler
                    if (now) handler.registerBreakpoint(breakpointRef()) else handler.unregisterBreakpoint(breakpointRef(), false)
                }
                Unit
            }
            else -> null
        }
    }

    private fun breakpointRef() = breakpoint

    /** How many times the platform's lazy default was built. */
    private var built = 0

    /** The manager's set, as `DapBreakpointManagerImpl.exceptionBreakpoints` holds it. */
    private val sent = HashSet<DapExceptionBreakpoint>()

    private val manager = proxy<DapBreakpointManager> { _, name, args ->
        when (name) {
            "addExceptionBreakpoint" -> sent.add(args[1] as DapExceptionBreakpoint)
            "removeExceptionBreakpoint" -> sent.remove(args[1] as DapExceptionBreakpoint)
            // DapBreakpointManagerImpl: a held breakpoint when there is one, else its lazy default,
            // whose building ticks the type's default breakpoint
            "findExceptionBreakpointOrDefault" -> return@proxy sent.firstOrNull() ?: run {
                if (built++ == 0) breakpoint.isEnabled = true
                DapExceptionBreakpoint.create(null, null, breakpoint)
            }
        }
        Unit
    }

    /** Runs each command to completion as it is posted, which is the order the platform keeps. */
    private val session = proxy<DapDebugSession> { _, name, args ->
        when (name) {
            "post" -> {
                @Suppress("UNCHECKED_CAST")
                val block = args[0] as suspend DapSessionContext.() -> Unit
                runBlocking { answeringContext(this) { _, _ -> Result.success(null) }.block() }
            }
            "getBreakpointManager" -> manager
            else -> null
        }
    }

    private val channel = ByBreakpointChannel(session, proxy<XDebugSession> { _, _, _ -> null }, ByDebugBackend.BPD)

    private val handler = ByExceptionBreakpointHandler(session, channel) { breakpoint }

    private fun filters(): Set<String?> = sent.map { it.filter }.toSet()

    @Test
    fun `registering sends one breakpoint per filter`() {
        properties.notifyOnRaise = true
        handler.registerBreakpoint(breakpoint)
        assertEquals(setOf("raised", "uncaught"), filters())
    }

    /** The bug: unticking "on raise" removed only `uncaught`, and `raised` kept stopping. */
    @Test
    fun `unticking a flag stops sending it`() {
        properties.notifyOnRaise = true
        handler.registerBreakpoint(breakpoint)

        properties.notifyOnRaise = false
        handler.unregisterBreakpoint(breakpoint, false)
        handler.registerBreakpoint(breakpoint)

        assertEquals(setOf("uncaught"), filters())
    }

    @Test
    fun `unregistering after the flags changed removes what was sent`() {
        handler.registerBreakpoint(breakpoint)
        properties.notifyOnTerminate = false
        properties.notifyOnRaise = true
        handler.unregisterBreakpoint(breakpoint, false)
        assertEquals(emptySet<String?>(), filters())
    }

    /** A second registration without an unregistration in between must not leave the first behind. */
    @Test
    fun `registering again replaces what was sent`() {
        properties.notifyOnRaise = true
        handler.registerBreakpoint(breakpoint)
        properties.notifyOnRaise = false
        handler.registerBreakpoint(breakpoint)
        assertEquals(setOf("uncaught"), filters())
    }

    /** A class goes beside the platform's request, which can carry none: never to its filters. */
    @Test
    fun `a class breakpoint is bpd's rule, not a filter`() {
        properties.exceptionClass = "KeyError"
        handler.registerBreakpoint(breakpoint)
        assertEquals(emptySet<String?>(), filters())
        assertEquals(
            listOf(mapOf("name" to "KeyError", "raised" to false, "uncaught" to true, "libraries" to true)),
            channel.launchArguments()["exceptionClasses"],
        )
        handler.unregisterBreakpoint(breakpoint, false)
        assertEquals(emptyList<Any>(), channel.launchArguments()["exceptionClasses"])
    }

    /**
     * The platform builds its default exception breakpoint the first time a stop matches none it
     * holds, and building it ticks *Any exception* (`createDefaultExceptionBreakpoint` sets
     * `isEnabled = true`, 263.9005). A class rule's stop matches none while *Any exception* is off,
     * so the first one turned the user's choice on for good, and with it `raised`. Built here
     * first, with the user's choice put back and nothing sent for the flip.
     */
    @Test
    fun `building the platform's default leaves a disabled Any exception disabled`() {
        enabled = false
        properties.notifyOnRaise = true
        handler.keepDefaultAsSet()
        assertEquals(false, enabled, "the user's choice")
        assertEquals(1, built, "built once, here")
        assertEquals(emptySet<String?>(), filters(), "the flip sent nothing")
    }

    /** Disabled mid-session: what is left holds no exception breakpoint, so a later stop would build it. */
    @Test
    fun `disabling Any exception builds the default before a stop can`() {
        properties.notifyOnRaise = true
        handler.registerBreakpoint(breakpoint)
        enabled = false
        handler.unregisterBreakpoint(breakpoint, false)
        assertEquals(false, enabled)
        assertEquals(1, built)
        assertEquals(emptySet<String?>(), filters())
    }

    @Test
    fun `an enabled Any exception is left as it is`() {
        handler.keepDefaultAsSet()
        assertEquals(true, enabled)
    }

    @Test
    fun `unregistering what was never registered sends nothing`() {
        handler.unregisterBreakpoint(breakpoint, false)
        assertEquals(emptySet<String?>(), filters())
    }

    private inline fun <reified T> proxy(crossinline answer: (Any, String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args!![0]
                "hashCode" -> System.identityHashCode(self)
                "toString" -> T::class.java.simpleName
                else -> answer(self, method.name, args ?: emptyArray())
            }
        } as T
}
