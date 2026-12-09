package dev.basedpython.pycharm.settings.ui

import com.intellij.openapi.options.UnnamedConfigurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import dev.basedpython.pycharm.lsp.imports.ByAutoImportOptions
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.settings.ByImportStyle
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import javax.swing.JComponent

/**
 * The import style is on two pages of one Settings dialog, basedpython's and Auto Import, and the
 * dialog applies both: a change made on either must hold whichever is applied second.
 */
@TestFixtures
class ByImportStyleRowTest {

    private val fixture by codeInsightFixture()

    private val settings get() = BasedPythonSettings.getInstance(fixture.project)
    private var kept = ByImportStyle.FROM
    private val created = mutableListOf<UnnamedConfigurable>()

    @BeforeEach
    fun keep() {
        kept = settings.importStyle
        settings.importStyle = ByImportStyle.FROM
    }

    @AfterEach
    fun restore() {
        runInEdtAndWait { created.forEach { it.disposeUIResources() } }
        settings.importStyle = kept
    }

    @Test
    fun `basedpython's page has the row`() = onEdt {
        val (page, combo) = open(BasedPythonConfigurable(fixture.project))
        assertEquals(ByImportStyle.FROM, combo.selectedItem)
        combo.selectedItem = ByImportStyle.MODULE
        assertTrue(page.isModified)
        page.apply()
        assertEquals(ByImportStyle.MODULE, settings.importStyle)
        assertFalse(page.isModified)
    }

    @Test
    fun `the Auto Import page has the row`() = onEdt {
        val (page, combo) = open(ByAutoImportOptions(fixture.project))
        combo.selectedItem = ByImportStyle.MODULE
        assertTrue(page.isModified)
        page.apply()
        assertEquals(ByImportStyle.MODULE, settings.importStyle)
        assertFalse(page.isModified)
    }

    @Test
    fun `a change on the Auto Import page holds when basedpython's page is applied after it`() = onEdt {
        val (own, _) = open(BasedPythonConfigurable(fixture.project))
        val (autoImport, combo) = open(ByAutoImportOptions(fixture.project))
        combo.selectedItem = ByImportStyle.MODULE
        autoImport.apply()
        own.apply()
        assertEquals(ByImportStyle.MODULE, settings.importStyle)
    }

    @Test
    fun `a change on basedpython's page holds when the Auto Import page is applied after it`() = onEdt {
        val (autoImport, _) = open(ByAutoImportOptions(fixture.project))
        val (own, combo) = open(BasedPythonConfigurable(fixture.project))
        combo.selectedItem = ByImportStyle.MODULE
        own.apply()
        autoImport.apply()
        assertEquals(ByImportStyle.MODULE, settings.importStyle)
    }

    /** Builds [page] as the Settings dialog does, and finds its import style combo box. */
    private fun <C : UnnamedConfigurable> open(page: C): Pair<C, ComboBox<*>> {
        created += page
        val component: JComponent = page.createComponent()!!
        page.reset()
        val combo = UIUtil.findComponentsOfType(component, ComboBox::class.java)
            .singleOrNull { box -> (0 until box.itemCount).any { box.getItemAt(it) is ByImportStyle } }
        assertNotNull(combo, "one import style combo box")
        return page to combo!!
    }
}
