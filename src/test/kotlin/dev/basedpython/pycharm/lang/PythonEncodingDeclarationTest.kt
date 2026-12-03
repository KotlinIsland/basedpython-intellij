package dev.basedpython.pycharm.lang

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** PEP 263's encoding declaration, read as python's tokenizer and `by` read it. */
class PythonEncodingDeclarationTest {

    @Test
    fun `it is on the first line, or on the second after a comment or a blank line`() {
        assertEquals("latin-1", PythonEncodingDeclaration.name("# -*- coding: latin-1 -*-\nx = 1\n"))
        assertEquals("utf-8", PythonEncodingDeclaration.name("#!/usr/bin/env python\n# coding=utf-8\n"))
        assertEquals("cp1252", PythonEncodingDeclaration.name("\n# vim: set fileencoding=cp1252 :\n"))
        // after code, and on the third line, there is none
        assertNull(PythonEncodingDeclaration.name("import os\n# coding: latin-1\n"))
        assertNull(PythonEncodingDeclaration.name("# one\n# two\n# coding: latin-1\n"))
        // not a comment, nor coding with no name after it
        assertNull(PythonEncodingDeclaration.name("x = '# coding: latin-1'\n"))
        assertEquals("latin-1", PythonEncodingDeclaration.name("# coding: # coding:latin-1\n"))
        assertNull(PythonEncodingDeclaration.name(""))
    }

    @Test
    fun `its name is python's, latin-1 and utf-8 as python spells them, and others as the JVM names them`() {
        assertEquals(Charsets.ISO_8859_1, PythonEncodingDeclaration.charsetNamed("latin-1"))
        assertEquals(Charsets.ISO_8859_1, PythonEncodingDeclaration.charsetNamed("ISO_8859_1"))
        assertEquals(Charsets.ISO_8859_1, PythonEncodingDeclaration.charsetNamed("iso-latin-1-unix"))
        assertEquals(Charsets.ISO_8859_1, PythonEncodingDeclaration.charsetNamed("latin1"))
        assertEquals(Charsets.UTF_8, PythonEncodingDeclaration.charsetNamed("utf-8-sig"))
        assertEquals(Charsets.UTF_8, PythonEncodingDeclaration.charsetNamed("utf8"))
        assertEquals("windows-1252", PythonEncodingDeclaration.charsetNamed("cp1252")?.name())
        assertEquals("EUC-JP", PythonEncodingDeclaration.charsetNamed("euc_jp")?.name())
        assertNull(PythonEncodingDeclaration.charsetNamed("no-such-encoding"))
    }

    @Test
    fun `a file's bytes declare it as its text does, and a byte order mark says utf-8`() {
        val latin = "# -*- coding: latin-1 -*-\nx = 'é'\n".toByteArray(Charsets.ISO_8859_1)
        assertEquals(Charsets.ISO_8859_1, PythonEncodingDeclaration.charset(latin))
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "x = 1\n".toByteArray()
        assertEquals(Charsets.UTF_8, PythonEncodingDeclaration.charset(bom))
        assertNull(PythonEncodingDeclaration.charset("x = 1\n".toByteArray()))
    }
}
