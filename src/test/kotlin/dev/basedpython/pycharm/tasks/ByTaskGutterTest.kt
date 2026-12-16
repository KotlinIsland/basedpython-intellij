package dev.basedpython.pycharm.tasks

import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.testFramework.junit5.fixture.projectFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Which lines of a task file get a run icon, and what clicking one runs.
 *
 * A real project on disk rather than the light one: only the configuration files at the project root
 * are read, and the light project's files are not under its base path.
 */
@TestApplication
@TestFixtures
class ByTaskGutterTest {

    private val project by projectFixture(openAfterCreation = true)

    private val preCommit = """
        repos:
          - repo: https://github.com/astral-sh/ruff-pre-commit
            rev: v0.3.0
            hooks:
              - id: ruff
                args: [--fix]
              - id: ruff-format
                stages: [pre-push]
    """.trimIndent() + "\n"

    private val lefthook = """
        pre-commit:
          commands:
            lint:
              run: ruff check {staged_files}
          scripts:
            "good_job.sh":
              runner: bash
        pre-push:
          jobs:
            - name: test
              run: pytest -q
    """.trimIndent() + "\n"

    private val pyproject = """
        [project]
        name = "app"

        [tool.pyprojectx.aliases]
        lint = "ruff check"
        test = { cmd = "pytest" }
    """.trimIndent() + "\n"

    private fun write(relative: String, text: String): VirtualFile {
        val path = Path.of(project.basePath!!).resolve(relative)
        path.parent.createDirectories()
        path.writeText(text)
        return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }

    /** The leaf that starts [column] characters into 0-based [line] of [file]. */
    private suspend fun leaf(file: VirtualFile, line: Int, column: Int? = null): PsiElement = readAction {
        val psi = PsiManager.getInstance(project).findFile(file)!!
        val document = PsiDocumentManager.getInstance(project).getDocument(psi)!!
        val start = document.getLineStartOffset(line)
        val offset = column?.let { start + it }
            ?: (start + document.getText(TextRange(start, document.getLineEndOffset(line)))
                .indexOfFirst { !it.isWhitespace() })
        psi.findElementAt(offset)!!
    }

    private suspend fun marker(file: VirtualFile, line: Int, column: Int? = null): RunLineMarkerContributor.Info? {
        val element = leaf(file, line, column)
        return readAction { ByTaskRunLineMarkerContributor().getInfo(element) }
    }

    /** The lines of [text] that get an icon, 0-based, as the gutter reads the file called [name]. */
    private fun lines(name: String, text: String): List<Int> = ByTaskGutter.tasksByLine(name, text).keys.sorted()

    @Test
    fun `each hook of a pre-commit file has an icon, and its repo none`() {
        // `- repo:` is line 1, the hooks' `- id:` lines 4 and 6
        assertEquals(listOf(4, 6), lines(".pre-commit-config.yaml", preCommit))
    }

    @Test
    fun `a lefthook hook, its commands, scripts and jobs each have one`() {
        // a hook is runnable itself, `lefthook run pre-commit`, as a test class is
        assertEquals(listOf(0, 2, 5, 7, 9), lines("lefthook.yml", lefthook))
    }

    @Test
    fun `each pyprojectx alias has one, and the rest of pyproject none`() {
        assertEquals(listOf(4, 5), lines("pyproject.toml", pyproject))
        assertEquals(emptyList<Int>(), lines("pyproject.toml", "[project]\nname = \"app\"\n"))
    }

    @Test
    fun `a file of another name has none`() {
        assertEquals(emptyList<Int>(), lines("hooks.yaml", preCommit))
    }

    /** The registrations: YAML's in the optional descriptor, TOML's in plugin.xml. */
    @Test
    fun `the platform asks this contributor about the yaml and toml files`() = onEdt {
        for (file in listOf(write(".pre-commit-config.yaml", preCommit), write("pyproject.toml", pyproject))) {
            val language = readAction { PsiManager.getInstance(project).findFile(file)!!.language }
            // so that it is basedpython-yaml.xml under test here, not the plain-text fallback
            assertEquals(if (file.extension == "yaml") "yaml" else "TOML", language.id)
            val contributors = RunLineMarkerContributor.EXTENSION.allForLanguageOrAny(language)
            assertTrue(contributors.any { it is ByTaskRunLineMarkerContributor }, "${file.name} is ${language.id}")
        }
    }

    @Test
    fun `the icon is on the first leaf of a task's line, and on no other leaf of it`() = onEdt {
        val file = write(".pre-commit-config.yaml", preCommit)

        assertNotNull(marker(file, 4))
        // `ruff`, after `- id: `
        assertNull(marker(file, 4, column = "      - id: ".length))
        // the repo line, and a hook's other keys
        assertNull(marker(file, 1))
        assertNull(marker(file, 5))
    }

    @Test
    fun `a toml alias has one too`() = onEdt {
        val file = write("pyproject.toml", pyproject)

        assertNotNull(marker(file, 4))
        assertNull(marker(file, 1))
    }

    @Test
    fun `a configuration file below the project root has none, as the task view lists none from it`() = onEdt {
        val file = write("packages/lib/.pre-commit-config.yaml", preCommit)

        assertNull(marker(file, 4))
    }

    /** The gutter is drawn beside the text as it is in the editor, not as it was last saved. */
    @Test
    fun `a hook typed and not yet saved has its icon`() = onEdt {
        val file = write(".pre-commit-config.yaml", preCommit)
        val document = readAction { FileDocumentManager.getInstance().getDocument(file)!! }
        val gutter = ByTaskGutter.getInstance(project)
        assertNull(readAction { gutter.taskAt(".pre-commit-config.yaml", document, 8) })

        writeCommandAction(project, "type a hook") {
            document.insertString(document.textLength, "      - id: ruff-check\n")
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }

        assertNotNull(marker(file, 8))
    }

    @Test
    fun `clicking runs the task on its line, as the task view would`() = onEdt {
        val file = write("lefthook.yml", lefthook)
        val element = leaf(file, 2)

        val configuration = readAction {
            ByTaskRunConfigurationProducer().createConfigurationFromContext(ConfigurationContext(element))
        }?.configuration as? ByTaskConfiguration

        assertNotNull(configuration)
        configuration!!
        assertEquals("lefthook: lint", configuration.name)
        assertEquals(listOf("run", "pre-commit", "--commands", "lint", "--all-files", "--no-tty"), configuration.arguments())
        val node = readAction { ByTaskGutter.getInstance(project).taskAt(element, atLineStart = true) }!!
        // the key the task view keeps this task's verdict under, so a run from here colours its row
        assertEquals(node.key, configuration.taskKey())
        assertTrue(readAction { ByTaskRunConfigurationProducer().isConfigurationFromContext(configuration, ConfigurationContext(element)) })
    }

    /** From anywhere on the line: the editor's Run, with the caret in the middle of it. */
    @Test
    fun `the editor's Run works from anywhere on the task's line`() = onEdt {
        val file = write("pyproject.toml", pyproject)
        val element = leaf(file, 4, column = "lint = ".length)

        val configuration = readAction {
            ByTaskRunConfigurationProducer().createConfigurationFromContext(ConfigurationContext(element))
        }?.configuration as? ByTaskConfiguration

        assertEquals(listOf("lint"), configuration?.arguments())
    }

    @Test
    fun `the icon shows how the task last ran`() = onEdt {
        val file = write("lefthook.yml", lefthook)
        val gutter = ByTaskGutter.getInstance(project)
        val element = leaf(file, 2)
        val lint = readAction { gutter.taskAt(element, atLineStart = true) }!!
        val service = ByTaskService.getInstance(project)
        assertSame(AllIcons.RunConfigurations.TestState.Run, marker(file, 2)?.icon)

        service.setOutcome(lint.key, ByTaskState.FAILED)
        assertSame(AllIcons.RunConfigurations.TestState.Red2, marker(file, 2)?.icon)
        // and the hook it is part of, run as a whole never, shows the worst of its tasks
        assertSame(AllIcons.RunConfigurations.TestState.Red2, marker(file, 0)?.icon)

        service.setOutcome(lint.key, ByTaskState.PASSED)
        assertSame(AllIcons.RunConfigurations.TestState.Green2, marker(file, 2)?.icon)
    }
}
