package dev.basedpython.pycharm.format

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.application.readAction
import com.intellij.psi.codeStyle.modifier.TransientCodeStyleSettings
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.lang.BasedPythonLanguage
import dev.basedpython.pycharm.lsp.ext.BuffFormatSettings
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import dev.basedpython.pycharm.testFramework.withLocksForbidden
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * A `.by` file's right margin and indent follow what `buff/formatSettings` says `buff` formats it
 * with, and the basedpython code style page and the status bar say what that is.
 */
@TestFixtures
class BuffFormatSettingsTest {

    private val fixture by codeInsightFixture()

    private val buff = BuffFormatSettings(
        lineLength = 100,
        indentWidth = 2,
        indentStyle = "space",
        quoteStyle = "single",
        lineEnding = "lf",
        configurationFile = null,
    )

    @Test
    fun `the right margin and indent are buff's`() = onEdt {
        val file = fixture.configureByText("a.by", "x = 1\n")
        BuffFormatSettingsService.getInstance(fixture.project).remember(file.virtualFile, buff)

        val settings = TransientCodeStyleSettings(file.virtualFile, fixture.project, CodeStyle.getSettings(fixture.project))
        assertTrue(BuffCodeStyleSettingsModifier().modifySettings(settings, file))
        val common = settings.getCommonSettings(BasedPythonLanguage)
        assertEquals(100, common.RIGHT_MARGIN)
        assertEquals(2, common.indentOptions!!.INDENT_SIZE)
        assertFalse(common.indentOptions!!.USE_TAB_CHARACTER)
    }

    @Test
    fun `a file buff has said nothing about keeps the page's values`() = onEdt {
        val file = fixture.configureByText("b.by", "x = 1\n")
        val settings = TransientCodeStyleSettings(file.virtualFile, fixture.project, CodeStyle.getSettings(fixture.project))
        assertFalse(BuffCodeStyleSettingsModifier().modifySettings(settings, file))
    }

    @Test
    fun `the page lists what buff resolved, and that no file configured it`() = onEdt {
        assertEquals(
            BuffResolvedSettings.Values(
                lineLength = "100",
                indent = "2 spaces",
                quoteStyle = "single",
                lineEnding = "lf",
                configuration = "no file, buff's defaults",
            ),
            BuffResolvedSettings.values(fixture.project, buff),
        )
    }

    @Test
    fun `a tab indent is named with its width`() = onEdt {
        val tabs = buff.copy(indentStyle = "tab", indentWidth = 8)
        assertEquals("tab, 8 wide", BuffResolvedSettings.values(fixture.project, tabs).indent)
    }

    @Test
    fun `the configuration file is named relative to the project`() = onEdt {
        val base = Path.of(fixture.project.basePath!!)
        val inside = buff.copy(configurationFile = base.resolve("sub/pyproject.toml").toUri().toString())
        assertEquals("sub/pyproject.toml", BuffResolvedSettings.configurationPath(fixture.project, inside))
        val outside = base.resolveSibling("elsewhere").resolve("ruff.toml")
        assertEquals(
            outside.toString(),
            BuffResolvedSettings.configurationPath(fixture.project, buff.copy(configurationFile = outside.toUri().toString())),
        )
    }

    @Test
    fun `the status bar shows buff's indent, where it was read from, and the page`() = onEdt {
        val file = fixture.configureByText("c.by", "x = 1\n")
        BuffFormatSettingsService.getInstance(fixture.project).remember(file.virtualFile, buff)
        val modifier = BuffCodeStyleSettingsModifier()
        val settings = TransientCodeStyleSettings(file.virtualFile, fixture.project, CodeStyle.getSettings(fixture.project))
        assertTrue(modifier.modifySettings(settings, file))

        val entry = readAction { modifier.getStatusBarUiContributor(settings) }!!
        // what the widget shows is formatted from what was read above, without asking anything
        val (text, tooltip) = withLocksForbidden { entry.getStatusText(file) to entry.tooltip!! }
        assertEquals("2 spaces", text)
        assertTrue(tooltip.contains("buff, its defaults, line length 100"), tooltip)
        assertEquals("Formatted by buff", entry.actionGroupTitle)
        // no configuration file: nothing to open but the page
        assertEquals(listOf("basedpython Code Style Settings…"), entry.getActions(file)!!.map { it.templateText })
    }

    @Test
    fun `a file buff has said nothing about has no buff entry`() = onEdt {
        val file = fixture.configureByText("d.by", "x = 1\n")
        val settings = TransientCodeStyleSettings(file.virtualFile, fixture.project, CodeStyle.getSettings(fixture.project))
        assertNull(readAction { BuffCodeStyleSettingsModifier().getStatusBarUiContributor(settings) })
    }
}
