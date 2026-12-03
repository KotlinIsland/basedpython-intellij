package dev.basedpython.pycharm.lang

import java.nio.charset.Charset
import java.nio.charset.IllegalCharsetNameException

/**
 * The encoding a python source declares itself in, as [PEP 263](https://peps.python.org/pep-0263/) has
 * it: a comment on its first line, or on its second where the first is blank or a comment, matching
 * `coding[:=]` and the encoding's name, `# -*- coding: latin-1 -*-`. Read as python's tokenizer reads
 * it, and as `by` does (`ruff_python_trivia::encoding_declaration`), from text or from a file's bytes,
 * whose first lines it is in are ascii in every encoding python reads a source in.
 *
 * A file of this language that python reads, a `.py` basedpython owns, is read and saved in it, as
 * python would read it ([BasedPythonFileType]).
 */
object PythonEncodingDeclaration {

    /** The charset [text], a python source's text, declares itself in; null where it declares none, or one this JVM has no charset of. */
    fun charset(text: CharSequence): Charset? = name(text)?.let(::charsetNamed)

    /** The charset [bytes], a python source's, declare themselves in; see [charset]. */
    fun charset(bytes: ByteArray): Charset? {
        // a byte order mark says utf-8, which a declaration may only repeat
        val bom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        if (bom) return Charsets.UTF_8
        // the first two lines, each byte a character: the declaration is ascii, which each encoding python reads a source in keeps
        val head = StringBuilder()
        var breaks = 0
        for (byte in bytes) {
            val character = (byte.toInt() and 0xFF).toChar()
            head.append(character)
            if (character == '\n' && ++breaks == 2) break
            if (head.length >= HEAD_LIMIT) break
        }
        return charset(head)
    }

    /** The name of the encoding [text] declares, as it is written: `latin-1` of `# coding: latin-1`. */
    fun name(text: CharSequence): String? {
        val first = lineAt(text, 0)
        declarationIn(text, first)?.let { return it }
        val content = text.subSequence(first.first, first.last)
        val nonBlank = content.firstOrNull { !isBlank(it) }
        // a second line is read only after a first that is blank or a comment
        if ((nonBlank != null && nonBlank != '#') || first.last == first.next) return null
        return declarationIn(text, lineAt(text, first.next))
    }

    /**
     * The charset python reads [name] as: its own spelling of utf-8 and latin-1 first, as its tokenizer
     * normalizes them, `utf-8-sig` and `iso-latin-1` among them, and then what this JVM names the same.
     */
    fun charsetNamed(name: String): Charset? {
        val normal = name.lowercase().replace('_', '-')
        val python = when {
            normal == "utf-8" || normal.startsWith("utf-8-") -> return Charsets.UTF_8
            LATIN_1.any { normal == it || normal.startsWith("$it-") } -> return Charsets.ISO_8859_1
            else -> normal
        }
        for (candidate in listOf(python, python.replace('-', '_'), python.replace("-", ""))) {
            val supported = try {
                Charset.isSupported(candidate)
            } catch (_: IllegalCharsetNameException) {
                false
            }
            if (supported) return Charset.forName(candidate)
        }
        return null
    }

    private val LATIN_1 = listOf("latin-1", "iso-8859-1", "iso-latin-1")

    /** Enough of a file's start to hold its first two lines, however long a comment they are. */
    private const val HEAD_LIMIT = 64 * 1024

    /** A line from [first], its content up to [last], and the next line's start, [next]. */
    private class Line(val first: Int, val last: Int, val next: Int)

    private fun lineAt(text: CharSequence, start: Int): Line {
        var index = start
        while (index < text.length && text[index] != '\n' && text[index] != '\r') index++
        if (index == text.length) return Line(start, index, index)
        val ending = if (text[index] == '\r' && index + 1 < text.length && text[index + 1] == '\n') 2 else 1
        return Line(start, index, index + ending)
    }

    private fun declarationIn(text: CharSequence, line: Line): String? {
        var hash = line.first
        while (hash < line.last && isBlank(text[hash])) hash++
        if (hash == line.last || text[hash] != '#') return null
        var from = hash + 1
        while (true) {
            val found = indexOf(text, "coding", from, line.last)
            if (found < 0) return null
            val after = found + "coding".length
            from = found + 1
            if (after >= line.last || (text[after] != ':' && text[after] != '=')) continue
            var nameStart = after + 1
            while (nameStart < line.last && (text[nameStart] == ' ' || text[nameStart] == '\t')) nameStart++
            var nameEnd = nameStart
            while (nameEnd < line.last && isNameCharacter(text[nameEnd])) nameEnd++
            if (nameEnd == nameStart) continue
            return text.subSequence(nameStart, nameEnd).toString()
        }
    }

    private fun indexOf(text: CharSequence, needle: String, from: Int, until: Int): Int {
        var index = from
        while (index + needle.length <= until) {
            if (text.regionMatches(index, needle, 0, needle.length)) return index
            index++
        }
        return -1
    }

    private fun isBlank(character: Char): Boolean = character == ' ' || character == '\t' || character == '\u000C'

    private fun isNameCharacter(character: Char): Boolean =
        character in 'a'..'z' || character in 'A'..'Z' || character in '0'..'9' || character == '-' || character == '_' || character == '.'
}
