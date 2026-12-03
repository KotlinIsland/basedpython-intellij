package dev.basedpython.pycharm.run.test.report

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** `actualLiteral` of a string, read as python's `repr` writes one. */
class ByActualLiteralTest {

    /**
     * What python 3.15.2 wrote as `repr` of each string, and the string: its own quotes, the quote it
     * escapes, and each character it does not print as itself, written as `\x`, `\u` or `\U`.
     */
    @Test
    fun `python's repr of a string reads back as the string`() {
        val written = listOf(
            "''" to "",
            "'a'" to "a",
            "\"it's\"" to "it's",
            "'say \"hi\"'" to "say \"hi\"",
            "'both \\' and \"'" to "both ' and \"",
            "'\\\\'" to "\\",
            "'\\n\\t'" to "\u000a\u0009",
            "'\\r'" to "\u000d",
            "'\\x00\\x7f\\x80\\xa0\\xad'" to "\u0000\u007f\u0080\u00a0\u00ad",
            "'\\u200b'" to "\u200b",
            "'\\udc80'" to "\udc80",
            "'\\ud800'" to "\ud800",
            "'\ud83d\ude00'" to "\ud83d\ude00",
            "'\\U000e0001'" to "\udb40\udc01",
            "'\u00e9\u20ac'" to "\u00e9\u20ac",
            "'\\u2028'" to "\u2028",
        )
        for ((repr, value) in written) assertEquals(value, ByActualLiteral.string(repr)?.value, repr)
    }

    @Test
    fun `a string is plain where python prints each of its characters as itself, a line break and a tab among them`() {
        val plain = listOf("''", "'a'", "\"it's\"", "'say \"hi\"'", "'both \\' and \"'", "'\\\\'", "'\\n\\t'", "'\u00e9\u20ac'", "'\ud83d\ude00'")
        val escaped = listOf("'\\r'", "'\\x00'", "'\\u200b'", "'\\udc80'", "'\\U000e0001'")
        for (repr in plain) assertEquals(true, ByActualLiteral.string(repr)?.plain, repr)
        for (repr in escaped) assertEquals(false, ByActualLiteral.string(repr)?.plain, repr)
    }

    @Test
    fun `anything but a string's repr is none`() {
        val others = listOf(
            "3", "-0.0", "None", "True", "b'a'", "(1, 'a')", "['a']", "{'a': 1}", "{'a', 'b'}", "'a' 'b'", "'a''", "'", "\"a'",
            "'\\q'", "'\\x4'", "'\\u12g4'", "'\\U00110000'", "'\\'", "'\\x\u0661\u0662'",
        )
        for (other in others) assertNull(ByActualLiteral.string(other), other)
    }
}
