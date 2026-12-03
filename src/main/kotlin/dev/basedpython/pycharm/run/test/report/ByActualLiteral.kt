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
     * A string as a `str`'s `repr` writes it: its [value], and whether each character of it is [plain]:
     * one python prints as itself, a quote, a backslash, a line break or a tab, which a string literal
     * of any quotes holds as its own escaping writes it. A carriage return is not, as python reads one
     * written as itself as a line break, nor is a character `repr` writes as `\x`, `\u` or `\U`: a
     * control character, an invisible one, half of a surrogate pair.
     */
    data class Str(val value: String, val plain: Boolean)

    /** The string [literal] reads back as; null where [literal] is not a `str`'s `repr`, as an int's, a bytes', a tuple's. */
    fun string(literal: String): Str? {
        if (literal.length < 2) return null
        val quote = literal[0]
        if ((quote != '\'' && quote != '"') || literal[literal.length - 1] != quote) return null
        val value = StringBuilder(literal.length)
        var plain = true
        var index = 1
        val end = literal.length - 1
        while (index < end) {
            val character = literal[index]
            if (character == quote) return null
            if (character != '\\') {
                value.append(character)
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
                value.append(
                    when (escape) {
                        '\\', '\'', '"' -> escape
                        'n' -> '\n'
                        't' -> '\t'
                        'r' -> '\r'
                        else -> return null
                    },
                )
                if (escape == 'r') plain = false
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
            plain = false
            value.appendCodePoint(codePoint)
            index = to
        }
        return Str(value.toString(), plain)
    }
}
