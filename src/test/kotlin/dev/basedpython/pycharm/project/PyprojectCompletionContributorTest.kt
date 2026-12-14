package dev.basedpython.pycharm.project

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.inspections.rules.ByRuleInspections
import dev.basedpython.pycharm.lsp.ext.BuffConfigOption
import dev.basedpython.pycharm.lsp.ext.BuffLinter
import dev.basedpython.pycharm.lsp.ext.BuffLinterCategory
import dev.basedpython.pycharm.lsp.ext.BuffRule
import dev.basedpython.pycharm.lsp.ext.ByRule
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * What the configuration files `buff` and `by` read are completed and documented with: each of
 * `buff`'s tables its own options, a value its choices or every rule selector, `[tool.basedpython.rules]`
 * `by`'s rules — all from what the servers answered, which these tests stand in for.
 */
@TestFixtures
class PyprojectCompletionContributorTest {

  private val fixture by codeInsightFixture()

  private lateinit var optionsBefore: BuffConfigOptions.State
  private lateinit var rulesBefore: ByRuleInspections.State

  @BeforeEach
  fun seed() {
    optionsBefore = BuffConfigOptions.getInstance().state
    rulesBefore = ByRuleInspections.getInstance().state
    BuffConfigOptions.getInstance().update(listOf(
      BuffConfigOption("line-length", "field", "The line length to use when enforcing long-lines violations.", "88", "int", "line-length = 120"),
      BuffConfigOption("target-version", "field", "The minimum Python version to target.", "\"py311\"", "\"py310\" | \"py311\" | \"py312\""),
      BuffConfigOption("lint", "section", "Configures how buff checks your code."),
      BuffConfigOption("lint.select", "field", "A list of rule codes or prefixes to enable.", null, "list[RuleSelector]"),
      BuffConfigOption("lint.ignore", "field", "A list of rule codes or prefixes to ignore.", "[]", "list[RuleSelector]"),
      BuffConfigOption("lint.preview", "field", "Whether to enable preview mode.", "false", "bool"),
      BuffConfigOption("lint.per-file-ignores", "field", "A list of mappings from file pattern to rule codes.", "{}", "dict[str, list[RuleSelector]]"),
      BuffConfigOption("lint.isort", "section", "Options for the `isort` plugin."),
      BuffConfigOption("lint.isort.known-first-party", "field", "A list of modules to consider first-party.", "[]", "list[str]"),
      BuffConfigOption("format", "section", "Options to configure code formatting."),
      BuffConfigOption("format.quote-style", "field", "Configures the preferred quote character for strings.", "\"double\"", "\"double\" | \"single\" | \"preserve\""),
    ))
    ByRuleInspections.getInstance().updateBuff(
      listOf(BuffRule("F401", "unused-import", "F", "unused", "sometimes", "stable", true, "# unused-import (F401)\n\nChecks for unused imports.")),
      listOf(BuffLinter("F", "Pyflakes", "https://pypi.org/project/pyflakes/"), BuffLinter("", "pycodestyle", categories = listOf(BuffLinterCategory("E", "Error"), BuffLinterCategory("W", "Warning")))),
    )
    ByRuleInspections.getInstance().update(listOf(ByRule("invalid-assignment", "detects invalid assignments", "error", "stable", "# invalid-assignment\n\nChecks for assignments.")))
    // a project with basedpython in it, the only kind buff reads `[tool.ruff]` for
    onEdt { fixture.addFileToProject("main.by", "") }
  }

  @AfterEach
  fun restore() {
    BuffConfigOptions.getInstance().loadState(optionsBefore)
    ByRuleInspections.getInstance().loadState(rulesBefore)
  }

  private fun offered(text: String, fileName: String = "pyproject.toml"): List<String> {
    fixture.configureByText(fileName, text)
    fixture.complete(CompletionType.BASIC)
    return fixture.lookupElementStrings.orEmpty()
  }

  @Test
  fun `format keys in the format table, and not the lint ones`() = onEdt {
    val keys = offered("[tool.ruff.format]\n<caret>\n")
    assertEquals(listOf("quote-style"), keys)
  }

  @Test
  fun `lint keys in the lint table, and not a subsection's`() = onEdt {
    val keys = offered("[tool.ruff.lint]\n<caret>\n")
    assertEquals(setOf("select", "ignore", "preview", "per-file-ignores"), keys.toSet())
  }

  /** `buff` rejects `quote-style` at the top of `[tool.ruff]`, so it is not offered there. */
  @Test
  fun `the top-level table gets only its own keys`() = onEdt {
    assertEquals(setOf("line-length", "target-version"), offered("[tool.ruff]\n<caret>\n").toSet())
  }

  @Test
  fun `no buff keys in a table that is not buff's`() = onEdt {
    assertEquals(emptyList<String>(), offered("[project]\nname = \"x\"\n<caret>\n"))
  }

  @Test
  fun `a choice of strings is offered as its choices, a boolean as true and false`() = onEdt {
    assertEquals(setOf("\"py310\"", "\"py311\"", "\"py312\""), offered("[tool.ruff]\ntarget-version = <caret>\n").toSet())
    assertEquals(setOf("true", "false"), offered("[tool.ruff.lint]\npreview = <caret>\n").toSet())
  }

  @Test
  fun `a rule selector is every rule, linter and category, bare inside a string`() = onEdt {
    val keys = offered("[tool.ruff.lint]\nselect = [\n  \"<caret>\"\n]\n")
    assertTrue(listOf("ALL", "F", "E", "W", "F401").all { it in keys }, keys.toString())
  }

  @Test
  fun `each value of per-file-ignores is rule selectors`() = onEdt {
    val keys = offered("[tool.ruff.lint.per-file-ignores]\n\"__init__.py\" = [\"<caret>\"]\n")
    assertTrue("F401" in keys, keys.toString())
  }

  @Test
  fun `table names inside a header, from buff's sections`() = onEdt {
    val keys = offered("[tool.ruff.l<caret>]\n")
    assertTrue("tool.ruff.lint" in keys && "tool.ruff.lint.isort" in keys, keys.toString())
  }

  @Test
  fun `a ruff toml is buff's from its top`() = onEdt {
    assertEquals(setOf("line-length", "target-version"), offered("<caret>\n", fileName = "ruff.toml").toSet())
    assertEquals(listOf("quote-style"), offered("[format]\n<caret>\n", fileName = ".ruff.toml"))
  }

  @Test
  fun `by's rules and levels in tool basedpython rules`() = onEdt {
    assertEquals(listOf("invalid-assignment"), offered("[tool.basedpython.rules]\n<caret>\n"))
    assertEquals(setOf("\"ignore\"", "\"warn\"", "\"error\""), offered("[tool.basedpython.rules]\ninvalid-assignment = <caret>\n").toSet())
  }

  /** There the project's ruff reads `[tool.ruff]`, and PyCharm's Ruff plugin completes it from that ruff. */
  @Test
  fun `nothing in a project without basedpython in it`() = onEdt {
    com.intellij.openapi.application.runWriteAction { fixture.findFileInTempDir("main.by")!!.delete(this) }
    assertEquals(emptyList<String>(), offered("[tool.ruff.lint]\n<caret>\n"))
    assertNull(docAt("[tool.ruff]\nline-<caret>length = 100\n"))
  }

  @Test
  fun `nothing in a toml file that is no configuration`() = onEdt {
    assertEquals(emptyList<String>(), offered("[tool.ruff.format]\n<caret>\n", fileName = "other.toml"))
  }

  private fun docAt(text: String, fileName: String = "pyproject.toml"): String? {
    fixture.configureByText(fileName, text)
    // through the platform, as Quick Documentation asks: so the provider's registration is tested too
    val targets = com.intellij.lang.documentation.impl.documentationTargets(fixture.file, fixture.caretOffset)
    return targets.filterIsInstance<PyprojectDocumentationTarget>().singleOrNull()?.html()
  }

  @Test
  fun `an option is documented by buff's description, type, default and example`() = onEdt {
    val doc = docAt("[tool.ruff]\nline-<caret>length = 100\n")!!
    assertTrue("line-length: int" in doc && "The line length to use" in doc && "88" in doc && "line-length" in doc, doc)
    val dotted = docAt("[tool.ruff]\nlint.sel<caret>ect = []\n")!!
    assertTrue("A list of rule codes" in dotted, dotted)
  }

  @Test
  fun `a section is documented on its header`() = onEdt {
    val doc = docAt("[tool.ruff.lint.is<caret>ort]\n")!!
    assertTrue("Options for the" in doc, doc)
  }

  @Test
  fun `a rule selector is documented by the rule, or the linter`() = onEdt {
    assertTrue("Checks for unused imports" in docAt("[tool.ruff.lint]\nselect = [\"F4<caret>01\"]\n")!!)
    val linter = docAt("[tool.ruff.lint]\nignore = [\"<caret>F\"]\n")!!
    assertTrue("<a href=\"https://pypi.org/project/pyflakes/\">Pyflakes</a>" in linter, linter)
  }

  @Test
  fun `a key of tool basedpython rules is documented by by's rule`() = onEdt {
    assertTrue("Checks for assignments" in docAt("[tool.basedpython.rules]\ninvalid-<caret>assignment = \"warn\"\n")!!)
  }

  @Test
  fun `nothing is documented outside the tools' tables`() = onEdt {
    assertNull(docAt("[project]\nna<caret>me = \"x\"\n"))
  }
}
