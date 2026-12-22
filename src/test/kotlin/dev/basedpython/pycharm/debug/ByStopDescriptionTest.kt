package dev.basedpython.pycharm.debug

import com.jetbrains.dap.protocol.StopReason
import com.jetbrains.dap.protocol.StoppedEventArguments
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * What a catchpoint's or a data breakpoint's stop caught, which only the `stopped` event says.
 *
 * Both events were captured off the wire from bpd 6cbd61f: a catchpoint on `open` with a condition,
 * and a data breakpoint on a dict's key that a function wrote; the paths are shortened.
 */
class ByStopDescriptionTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun event(body: String): StoppedEventArguments = json.decodeFromString(StoppedEventArguments.serializer(), body)

    private val caught = """
        {"allThreadsStopped": false, "hitBreakpointIds": [], "preserveFocusHint": false, "reason": "catchpoint",
         "description": "catchpoint [1] caught `open(\"data.json\" (9 characters), \"w\" (1 characters), 16778753)` at /t/prog.py:12, before it happened",
         "text": "catchpoint [1] caught `open(\"data.json\" (9 characters), \"w\" (1 characters), 16778753)` at /t/prog.py:12, before it happened",
         "threadId": 1}
    """

    private val written = """
        {"allThreadsStopped": false, "hitBreakpointIds": [1], "preserveFocusHint": false, "reason": "data breakpoint",
         "description": "`timeout` in the `dict` at 0x10567e240 changed by `bump` at /t/prog.py:7: 1 before, 5 after — held at /t/prog.py:8, after the write",
         "threadId": 1}
    """

    @Test
    fun `a catchpoint's stop says what it caught, before it happened`() {
        assertEquals(
            "catchpoint [1] caught 'open(\"data.json\" (9 characters), \"w\" (1 characters), 16778753)' at /t/prog.py:12, before it happened",
            ByStopDescription.of(event(caught)),
        )
    }

    @Test
    fun `a data breakpoint's stop says what was written, and where`() {
        assertEquals(
            "'timeout' in the 'dict' at 0x10567e240 changed by 'bump' at /t/prog.py:7: 1 before, 5 after — held at /t/prog.py:8, after the write",
            ByStopDescription.of(event(written)),
        )
    }

    /** An exception's description is the platform's to show, from `exceptionInfo`; a line breakpoint's stop is its position. */
    @Test
    fun `other stops are left to the platform`() {
        assertNull(ByStopDescription.of(event("""{"reason": "exception", "description": "ValueError raised", "threadId": 1}""")))
        assertNull(ByStopDescription.of(event("""{"reason": "breakpoint", "description": "hit", "threadId": 1}""")))
        assertNull(ByStopDescription.of(null))
    }

    @Test
    fun `a stop that says nothing is nothing`() {
        assertNull(ByStopDescription.of(event("""{"reason": "catchpoint", "threadId": 1}""")))
        assertNull(ByStopDescription.of(event("""{"reason": "data breakpoint", "description": " ", "threadId": 1}""")))
    }

    @Test
    fun `the reasons are the ones bpd sends`() {
        assertEquals(StopReason("catchpoint"), ByStopDescription.CATCHPOINT)
        assertEquals(StopReason.DataBreakpoint, event(written).reason)
    }
}
