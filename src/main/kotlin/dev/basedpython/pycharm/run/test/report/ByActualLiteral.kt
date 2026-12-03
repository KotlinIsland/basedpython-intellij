package dev.basedpython.pycharm.run.test.report

/**
 * The actual value of a failed `==` as `by` sends it, `actualLiteral`: a python literal on one line that
 * reads back as exactly that value, which is python's `repr` of it. Of a `str`, the string it reads back
 * as ([string]).
 *
 * Read exactly as python's `repr` of a `str` writes one: in `'` quotes, or in `"` where it holds a `'`
 * and no `"`, the quote and a backslash escaped, `\t`, `\n` and `\r`, and every other character python
 * does not print as itself as `\xhh`, `\uhhhh` or `\Uhhhhhhhh`, half of a surrogate pair among them.
 * Anything else is not a `str`'s `repr`, and null.
 */
internal object ByActualLiteral {

    /**
     * A string as a `str`'s `repr` writes it: its [value], and whether that is [exact], a string of the
     * str's very characters. A python `str` is of code points and a string here of UTF-16 units, which
     * hold every code point a `str` can, half of a surrogate pair too, each as itself: but not a high
     * half right before a low one, as `'\ud83d\ude00'`, two code points UTF-16 holds as the one character
     * they make, `😀`, which is another `str`. So is `by`'s text of it, as teamcity's escapes are UTF-16.
     */
    data class Str(val value: String, val exact: Boolean)

    /** The string [literal] reads back as; null where [literal] is not a `str`'s `repr`, as an int's, a bytes', a tuple's. */
    fun string(literal: String): Str? {
        if (literal.length < 2) return null
        val quote = literal[0]
        if ((quote != '\'' && quote != '"') || literal[literal.length - 1] != quote) return null
        val value = StringBuilder(literal.length)
        var exact = true
        // the code point appended last, whose high half a low one after it would pair with
        var last = -1
        var index = 1
        val end = literal.length - 1
        while (index < end) {
            val character = literal[index]
            if (character == quote) return null
            if (character != '\\') {
                value.append(character)
                last = character.code
                index++
                continue
            }
            if (index + 1 >= end) return null
            val escape = literal[index + 1]
            val digits = when (escape) {
                'x' -> 2
                'u' -> 4
                'U' -> 8
                else -> 0
            }
            if (digits == 0) {
                val escaped = when (escape) {
                    '\\', '\'', '"' -> escape
                    'n' -> '\n'
                    't' -> '\t'
                    'r' -> '\r'
                    else -> return null
                }
                value.append(escaped)
                last = escaped.code
                index += 2
                continue
            }
            val to = index + 2 + digits
            if (to > end) return null
            var codePoint = 0
            for (at in index + 2 until to) {
                // python's hex digits, not any script's that Character.digit reads
                val digit = when (val hex = literal[at]) {
                    in '0'..'9' -> hex - '0'
                    in 'a'..'f' -> hex - 'a' + 10
                    in 'A'..'F' -> hex - 'A' + 10
                    else -> return null
                }
                codePoint = codePoint * 16 + digit
                if (codePoint > Character.MAX_CODE_POINT) return null
            }
            if (last in Char.MIN_HIGH_SURROGATE.code..Char.MAX_HIGH_SURROGATE.code && codePoint in Char.MIN_LOW_SURROGATE.code..Char.MAX_LOW_SURROGATE.code) exact = false
            value.appendCodePoint(codePoint)
            last = codePoint
            index = to
        }
        return Str(value.toString(), exact)
    }
}
