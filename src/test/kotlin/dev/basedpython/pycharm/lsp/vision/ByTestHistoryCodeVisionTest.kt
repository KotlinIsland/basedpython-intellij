package dev.basedpython.pycharm.lsp.vision

import com.intellij.codeInsight.codeVision.CodeVisionProvider
import com.intellij.codeInsight.codeVision.CodeVisionRelativeOrdering
import com.intellij.codeInsight.codeVision.CodeVisionState
import com.intellij.codeInsight.codeVision.settings.CodeVisionGroupSettingProvider
import com.intellij.codeInsight.codeVision.ui.model.TextCodeVisionEntry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.run.model.ByFabricatedTests
import dev.basedpython.pycharm.run.model.ByProgramModel
import dev.basedpython.pycharm.run.model.ByTestItem
import dev.basedpython.pycharm.run.test.history.ByTestHistory
import dev.basedpython.pycharm.run.test.history.ByTestOutcome
import dev.basedpython.pycharm.run.test.history.ByTestRun
import dev.basedpython.pycharm.run.test.tree.ByTestKeys
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The lines above each test from its run history: on a `by/testItems` answer written to the agreed
 * format ([ByFabricatedTests]) and a history seeded as runs would leave it, what each provider draws, over
 * which declaration, and that a test with no history, a class and a case get nothing of their own.
 */
@TestFixtures
class ByTestHistoryCodeVisionTest {

    private val fixture by codeInsightFixture()

    private val project get() = fixture.project

    private val now = System.currentTimeMillis()

    private var index = 0

    private fun addTestFile(): VirtualFile =
        fixture.addFileToProject("tests/test_vision${index++}.by", ByFabricatedTests.SOURCE).virtualFile.also {
            ByProgramModel.getInstance(project).rememberTestItems(it, ByFabricatedTests.ITEMS)
        }

    private fun seed(file: VirtualFile, id: String, outcome: ByTestOutcome, runId: Long, duration: Long? = 12, ago: Long = 2 * MINUTE) {
        ByTestHistory.getInstance(project).record(ByTestKeys.of(project, file, id), ByTestRun(outcome, duration, now - ago, runId))
    }

    /** What [provider] draws over [file]: each entry's text, and the first line of what it spans. */
    private fun drawn(
        provider: ByTestHistoryCodeVisionProvider,
        file: VirtualFile,
        items: List<ByTestItem> = ByFabricatedTests.ITEMS,
    ): List<Pair<String, String>> {
        val document = checkNotNull(PsiDocumentManager.getInstance(project).getDocument(checkNotNull(fixture.psiManager.findFile(file))))
        return provider.entries(project, file, document, items, now).map { (range, entry) ->
            (entry as TextCodeVisionEntry).text to document.getText(range).lineSequence().first()
        }
    }

    @Test
    fun `a test with no history has no line`() = onEdt {
        val file = addTestFile()
        // a test elsewhere has run, so the history is not empty
        seed(addTestFile(), "test_ok", ByTestOutcome.PASSED, 1)
        assertEquals(emptyList<Pair<String, String>>(), drawn(ByLastRunCodeVisionProvider(), file))
        assertEquals(emptyList<Pair<String, String>>(), drawn(ByFlakyCodeVisionProvider(), file))
    }

    /** A test that always passes is not flaky; a class has no line of its own, though its test has. */
    @Test
    fun `the last run is drawn above the test, from its decorators`() = onEdt {
        val file = addTestFile()
        seed(file, "test_ok", ByTestOutcome.PASSED, 1, duration = 40, ago = 3 * MINUTE)
        seed(file, "test_ok", ByTestOutcome.PASSED, 2, duration = 12, ago = 2 * MINUTE)
        seed(file, "TestGroup::test_in_class", ByTestOutcome.FAILED, 2, duration = 1500, ago = 2 * HOUR)
        seed(file, "TestGroup", ByTestOutcome.FAILED, 2, duration = 1500, ago = 2 * HOUR)
        assertEquals(
            listOf("12 ms, 2 min ago" to "def test_ok():", "1.5 s, 2 h ago" to "def test_in_class(self):"),
            drawn(ByLastRunCodeVisionProvider(), file),
        )
        assertEquals(emptyList<Pair<String, String>>(), drawn(ByFlakyCodeVisionProvider(), file))
    }

    /**
     * A parametrized test's line sums its cases run by run, and its cases' rows get none: run 1 failed
     * one case of two, run 2 passed both.
     */
    @Test
    fun `a parametrized test's line sums its cases`() = onEdt {
        val file = addTestFile()
        seed(file, "test_number[10]", ByTestOutcome.PASSED, 1, duration = 5, ago = 10 * MINUTE)
        seed(file, "test_number[20]", ByTestOutcome.FAILED, 1, duration = 7, ago = 10 * MINUTE)
        seed(file, "test_number[10]", ByTestOutcome.PASSED, 2, duration = 4, ago = 5 * MINUTE)
        seed(file, "test_number[20]", ByTestOutcome.PASSED, 2, duration = 6, ago = 5 * MINUTE)
        assertEquals(listOf("10 ms, 5 min ago" to "@pytest.mark.parametrize(\"number\", [10, 20])"), drawn(ByLastRunCodeVisionProvider(), file))
        assertEquals(
            listOf("failed 1 of last 2 · run until it fails" to "@pytest.mark.parametrize(\"number\", [10, 20])"),
            drawn(ByFlakyCodeVisionProvider(), file),
        )
    }

    /**
     * The cases pytest ran are the test's too when `by` named none of them, as a `by` from main did for a
     * parametrized function of a `.py`: `test_number[10]` is a case of `test_number` by its name, and
     * `test_numbers` is not.
     */
    @Test
    fun `cases by never named are summed by their names`() = onEdt {
        val file = addTestFile()
        val unnamed = ByFabricatedTests.ITEMS.map { if (it.name == "test_number") it.copy(children = emptyList()) else it }
        seed(file, "test_number[10]", ByTestOutcome.PASSED, 1, duration = 5)
        seed(file, "test_number[20]", ByTestOutcome.FAILED, 1, duration = 7)
        seed(file, "test_number[20]", ByTestOutcome.PASSED, 2, duration = 6)
        seed(file, "test_numbers", ByTestOutcome.FAILED, 2, duration = 1000)
        assertEquals(listOf("6 ms, 2 min ago" to "@pytest.mark.parametrize(\"number\", [10, 20])"), drawn(ByLastRunCodeVisionProvider(), file, unnamed))
        assertEquals(
            listOf("failed 1 of last 2 · run until it fails" to "@pytest.mark.parametrize(\"number\", [10, 20])"),
            drawn(ByFlakyCodeVisionProvider(), file, unnamed),
        )
    }

    @Test
    fun `a test that both passed and failed is flaky, one that only failed is not`() = onEdt {
        val file = addTestFile()
        for (run in 1L..10L) seed(file, "test_ok", if (run in setOf(2L, 5L, 9L)) ByTestOutcome.FAILED else ByTestOutcome.PASSED, run)
        for (run in 1L..10L) seed(file, "TestGroup::test_in_class", ByTestOutcome.FAILED, run)
        assertEquals(listOf("failed 3 of last 10 · run until it fails" to "def test_ok():"), drawn(ByFlakyCodeVisionProvider(), file))
    }

    /** What the editor's code vision host is given: the same, from the file the editor shows, and nothing for a file `by` does not serve. */
    @Test
    fun `the editor's file is asked about, and only one by serves`() = onEdt {
        val file = addTestFile()
        seed(file, "test_ok", ByTestOutcome.PASSED, 1)
        fixture.openFileInEditor(file)
        val state = ByLastRunCodeVisionProvider().computeCodeVision(fixture.editor, Unit)
        assertTrue(state.isReady)
        assertEquals(listOf("12 ms, 2 min ago"), state.result.map { (it.second as TextCodeVisionEntry).text })

        val text = fixture.addFileToProject("tests/notes.txt", ByFabricatedTests.SOURCE).virtualFile
        fixture.openFileInEditor(text)
        assertEquals(CodeVisionState.Ready(emptyList()).result, ByLastRunCodeVisionProvider().computeCodeVision(fixture.editor, Unit).result)
    }

    /**
     * Registered as code vision providers under one switch of their own, *Test run history*, the last run
     * first on the line and the flaky line after it.
     */
    @Test
    fun `both lines are one switch, the last run first`() = onEdt {
        val ours = CodeVisionProvider.providersExtensionPoint.extensionList
            .filterIsInstance<ByTestHistoryCodeVisionProvider>()
            .associateBy { it.id }
        assertEquals(ByTestHistoryCodeVision.IDS.toSet(), ours.keys)
        assertTrue(ours.values.all { it.groupId == ByTestHistoryCodeVision.GROUP_ID })
        val first = ours.getValue(ByTestHistoryCodeVision.LAST_RUN_ID).relativeOrderings
        assertTrue(first[0] is CodeVisionRelativeOrdering.CodeVisionRelativeOrderingFirst)
        assertEquals(ByUsagesCodeVisionProvider.ID, (first[1] as CodeVisionRelativeOrdering.CodeVisionRelativeOrderingBefore).id)
        val after = ours.getValue(ByTestHistoryCodeVision.FLAKY_ID).relativeOrderings.single() as CodeVisionRelativeOrdering.CodeVisionRelativeOrderingAfter
        assertEquals(ByTestHistoryCodeVision.LAST_RUN_ID, after.id)
        val group = CodeVisionGroupSettingProvider.EP.EXTENSION_POINT_NAME.extensionList
            .single { it.groupId == ByTestHistoryCodeVision.GROUP_ID }
        assertEquals("Test run history", group.groupName)
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
