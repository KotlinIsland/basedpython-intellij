package dev.basedpython.pycharm.editor.scope

import com.intellij.codeInsight.hints.InlayHintsSettings
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.ui.components.JBCheckBox
import com.intellij.util.system.OS
import com.intellij.util.ui.UIUtil
import dev.basedpython.pycharm.lang.BasedPythonLanguage
import dev.basedpython.pycharm.lsp.outline.OutlineSpec
import dev.basedpython.pycharm.settings.ui.ByInlayHintsConfigurable
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import kotlinx.coroutines.delay
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Point
import java.awt.event.InputEvent
import java.awt.event.MouseEvent

/**
 * Switching scope ends off and on, from a right click on one and from basedpython's Inlay Hints page,
 * and that both are the platform's own switch for them.
 */
@TestFixtures
class ByScopeEndHintsTest {

    private val fixture by codeInsightFixture()

    private val text = """
        |def f():
        |    if coin():
        |        print(1)
        |        print(2)
        |    print(3)
        |""".trimMargin()

    private val outline: OutlineSpec.Suite.() -> Unit = {
        def("def f():") {
            compound {
                clause("if coin():") {
                    call("print(1)")
                    call("print(2)")
                }
            }
            call("print(3)")
        }
    }

    @AfterEach
    fun restore() = onEdt {
        InlayHintsSettings.instance().changeHintTypeStatus(ByScopeEndHints.KEY, BasedPythonLanguage, true)
    }

    /** The lines the editor draws a scope end below, once the highlighting pass has drawn [expected] or 10 s have gone by. */
    private suspend fun drawn(expected: List<Int>): List<Int> {
        val document = fixture.editor.document
        val deadline = System.nanoTime() + 10_000_000_000
        while (true) {
            fixture.doHighlighting()
            val lines = fixture.editor.inlayModel.getBlockElementsInRange(0, document.textLength)
                .filter { !it.properties.isShownAbove }
                .map { document.getLineNumber(it.offset) }
            if (lines == expected || System.nanoTime() > deadline) return lines
            // lets the redraw the switch asked for run on the EDT
            delay(20)
        }
    }

    private fun open() {
        fixture.configureByText("a.by", text)
        OutlineSpec.remember(fixture.project, fixture.editor.document, outline)
    }

    private fun texts(group: DefaultActionGroup): List<String> = group.getChildren(ActionManager.getInstance()).map {
        if (it is Separator) "--${it.text.orEmpty()}" else it.templateText.orEmpty()
    }

    private fun perform(group: DefaultActionGroup, text: String) {
        val action = group.getChildren(ActionManager.getInstance()).first { it.templateText == text }
        action.actionPerformed(TestActionEvent.createTestEvent(SimpleDataContext.getProjectContext(fixture.project)))
    }

    private fun click(button: Int, modifiers: Int = 0): MouseEvent {
        val mask = modifiers or when (button) {
            MouseEvent.BUTTON3 -> InputEvent.BUTTON3_DOWN_MASK
            else -> InputEvent.BUTTON1_DOWN_MASK
        }
        return MouseEvent(fixture.editor.contentComponent, MouseEvent.MOUSE_CLICKED, 0L, mask, 1, 1, 1, false, button)
    }

    @Test
    fun `its menu goes to the header, hides scope ends and opens their settings`() = onEdt {
        var went = 0
        val menu = ByScopeEndMenu(fixture.project, "if coin()", { went++ }, display = { _, _ -> })
        val group = menu.group()
        assertEquals(
            listOf("Go to if coin()", "--Scope ends", "Hide Scope Ends", "--", "Inlay Hints Settings…"),
            texts(group),
        )
        perform(group, "Go to if coin()")
        assertEquals(1, went)
    }

    @Test
    fun `a right click opens the menu and a click goes to the header, each consumed`() = onEdt {
        open()
        var went = 0
        var shown = 0
        val menu = ByScopeEndMenu(fixture.project, "if coin()", { went++ }, display = { _, _ -> shown++ })
        val echo = ByScopeEndPresentation(fixture.editor, "╰ if coin()", 4, { went++ }, menu)

        val right = click(MouseEvent.BUTTON3)
        echo.mouseClicked(right, Point(1, 1))
        assertEquals(1 to 0, shown to went)
        assertTrue(right.isConsumed)

        val left = click(MouseEvent.BUTTON1)
        echo.mouseClicked(left, Point(1, 1))
        assertEquals(1 to 1, shown to went)
        assertTrue(left.isConsumed)

        // Ctrl+click is a right click on macOS, and a click elsewhere
        echo.mouseClicked(click(MouseEvent.BUTTON1, InputEvent.CTRL_DOWN_MASK), Point(1, 1))
        assertEquals(if (OS.CURRENT == OS.macOS) 2 to 1 else 1 to 2, shown to went)
    }

    @Test
    fun `hide scope ends takes them out of the editor, through the platform's switch for them`() = onEdt {
        open()
        assertEquals(listOf(3), drawn(listOf(3)))

        perform(ByScopeEndMenu(fixture.project, "if coin()", {}, display = { _, _ -> }).group(), "Hide Scope Ends")
        assertFalse(InlayHintsSettings.instance().hintsEnabled(ByScopeEndHints.KEY, BasedPythonLanguage))
        assertEquals(emptyList<Int>(), drawn(emptyList()))

        ByScopeEndHints.setEnabled(true)
        assertEquals(listOf(3), drawn(listOf(3)))
    }

    @Test
    fun `basedpython's Inlay Hints page has the switch, applied on Apply`() = onEdt {
        open()
        val page = ByInlayHintsConfigurable(fixture.project)
        try {
            val component = page.createComponent()
            page.reset()
            val box = UIUtil.findComponentsOfType(component, JBCheckBox::class.java).single { it.text == "Show scope ends" }
            assertTrue(box.isSelected)
            assertFalse(page.isModified)

            box.doClick()
            assertTrue(page.isModified)
            // nothing changes before Apply
            assertTrue(ByScopeEndHints.isEnabled())

            page.apply()
            assertFalse(ByScopeEndHints.isEnabled())
            assertFalse(page.isModified)
            assertEquals(emptyList<Int>(), drawn(emptyList()))

            // switched back on elsewhere, the page shows it on Reset
            ByScopeEndHints.setEnabled(true)
            assertTrue(page.isModified)
            page.reset()
            assertTrue(box.isSelected)
            assertFalse(page.isModified)
        } finally {
            page.disposeUIResources()
        }
    }
}
