package dev.basedpython.pycharm.debug

import com.intellij.xdebugger.breakpoints.XBreakpoint
import com.jetbrains.dap.protocol.StopReason
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/** Which stops [ByUnclaimedStop] shows where the platform would let them go. */
class ByUnclaimedStopTest {

    private fun breakpoint(enabled: Boolean): XBreakpoint<*> =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(XBreakpoint::class.java)) { _, method, _ ->
            when (method.name) {
                "isEnabled" -> enabled
                "hashCode" -> 0
                else -> null
            }
        } as XBreakpoint<*>

    /** A `LookupError` rule's stop on a `KeyError`, with *Any exception* unticked: measured let go before this. */
    @Test
    fun `an exception stop on a disabled Any exception is shown`() {
        assertTrue(ByUnclaimedStop.isShown(StopReason.Exception, listOf(breakpoint(enabled = false))))
    }

    @Test
    fun `an exception stop an enabled breakpoint claims is the platform's`() {
        assertFalse(ByUnclaimedStop.isShown(StopReason.Exception, listOf(breakpoint(enabled = true))))
        assertFalse(ByUnclaimedStop.isShown(StopReason.Exception, listOf(breakpoint(false), breakpoint(true))))
    }

    @Test
    fun `a line breakpoint's stop on a disabled breakpoint is let go, as the platform does`() {
        assertFalse(ByUnclaimedStop.isShown(StopReason.Breakpoint, listOf(breakpoint(enabled = false))))
    }

    /**
     * bpd's catchpoint stop names no breakpoint (`hitBreakpointIds: []`), which the platform reads as
     * the line breakpoints of its line: a disabled one there would let the catch go.
     */
    @Test
    fun `a catchpoint's stop is shown whatever breakpoints its line has`() {
        assertTrue(ByUnclaimedStop.isShown(ByStopDescription.CATCHPOINT, emptyList()))
        assertTrue(ByUnclaimedStop.isShown(ByStopDescription.CATCHPOINT, listOf(breakpoint(enabled = false))))
        assertTrue(ByUnclaimedStop.isShown(ByStopDescription.CATCHPOINT, listOf(breakpoint(enabled = true))))
    }

    @Test
    fun `a stop with no hit is the platform's, which shows it`() {
        assertFalse(ByUnclaimedStop.isShown(StopReason.Exception, emptyList()))
    }
}
