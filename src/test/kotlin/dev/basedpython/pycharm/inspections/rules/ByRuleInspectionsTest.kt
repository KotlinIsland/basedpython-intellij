package dev.basedpython.pycharm.inspections.rules

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.codeInspection.ex.InspectionToolRegistrar
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.util.JDOMUtil
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import com.intellij.profile.codeInspection.ProjectInspectionProfileManager
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.lsp.ext.BuffLinter
import dev.basedpython.pycharm.lsp.ext.BuffRule
import dev.basedpython.pycharm.lsp.ext.ByRule
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * `by`'s rules as inspections: one per rule in the profile, at the rule's default level, and what a
 * profile changes about one is what a diagnostic of the rule is drawn as, and what `by` is told.
 */
@TestFixtures
class ByRuleInspectionsTest {

    private val fixture by codeInsightFixture()

    private val rules = listOf(
        ByRule("unresolved-reference", "detects references to names that are not defined", "error", "stable"),
        ByRule("possibly-unresolved-reference", "detects references to possibly undefined names", "warn", "stable"),
        ByRule("unused-ignore-comment", "detects unused ignore comments", "ignore", "preview"),
    )

    /**
     * The rules are the application's, so the ones a test makes would stay for every test after it:
     * three rules that are not `invalid-argument-type` left that code no rule, and `ExplainRuleFixTest`
     * offered no fix for it when it ran later in the same JVM (measured). Read before each test, not
     * as the class is made: the application is up only by then, where this class runs first.
     */
    private lateinit var rulesBefore: ByRuleInspections.State

    @BeforeEach
    fun keepRules() {
        rulesBefore = ByRuleInspections.getInstance().state
    }

    @AfterEach
    fun restoreRules() {
        ByRuleInspections.getInstance().loadState(rulesBefore)
    }

    private fun profile(): InspectionProfileImpl {
        ByRuleInspections.getInstance().update(rules)
        ByRuleInspections.getInstance().installEverywhere()
        return InspectionProjectProfileManager.getInstance(fixture.project).currentProfile
    }

    private val buffRules = listOf(
        BuffRule("F401", "unused-import", "F", "`{name}` imported but unused", "sometimes", "stable", defaultSelected = true,
            documentation = "# unused-import (F401)\n\n## What it does\nChecks for unused imports.\n\n```python\nimport os\n```"),
        BuffRule("B006", "mutable-argument-default", "B", "Do not use mutable data structures for argument defaults", "sometimes", "stable", defaultSelected = false),
    )
    private val linters = listOf(BuffLinter("F", "Pyflakes"), BuffLinter("B", "flake8-bugbear"))

    @Test
    fun `buff's rules are inspections by linter, on where the default selection has them, described by their documentation`() = onEdt {
        ByRuleInspections.getInstance().updateBuff(buffRules, linters)
        ByRuleInspections.getInstance().installEverywhere()
        val profile = InspectionProjectProfileManager.getInstance(fixture.project).currentProfile
        val unused = profile.getInspectionTool("BuffRule_F401", fixture.project)!!
        assertEquals("unused-import (F401)", unused.displayName)
        assertEquals(listOf("basedpython", "buff rules", "Pyflakes"), unused.groupPath.toList())
        assertEquals(HighlightDisplayLevel.WARNING, unused.defaultLevel)
        assertTrue(profile.isToolEnabled(HighlightDisplayKey.find("BuffRule_F401")))
        assertFalse(profile.isToolEnabled(HighlightDisplayKey.find("BuffRule_B006")))
        val description = unused.loadDescription()!!
        assertTrue("<h1>unused-import (F401)</h1>" in description && "<h2>What it does</h2>" in description && "<code>" in description, description)
        assertTrue("```" !in description && "# unused" !in description, description)
        // a rule with no documentation is described by its summary
        assertTrue("Do not use mutable data structures" in profile.getInspectionTool("BuffRule_B006", fixture.project)!!.loadDescription()!!)
        assertTrue(ByRuleInspections.getInstance().mayBeRule(RuleOwner.BUFF, "F401"))
        assertFalse(ByRuleInspections.getInstance().mayBeRule(RuleOwner.BUFF, "invalid-assignment"))
    }

    @Test
    fun `a buff rule with no code, as a preview rule with only a name, is no inspection`() = onEdt {
        // buff/rules gives such a rule without a code; Gson leaves the default
        val codeless = BuffRule(name = "pytest-fixture-autouse", summary = "autouse", status = "preview")
        ByRuleInspections.getInstance().updateBuff(buffRules + codeless + codeless.copy(name = "another"), linters)
        assertEquals(listOf("F401", "B006"), ByRuleInspections.getInstance().buffRules.map { it.code })
        assertEquals(1, ByRuleInspections.getInstance().inspected().count { it.shortName == "BuffRule_F401" })
        assertTrue(ByRuleInspections.getInstance().inspected().none { it.shortName == RuleOwner.BUFF.shortName("") })
    }

    @Test
    fun `a by rule's description is its documentation`() = onEdt {
        ByRuleInspections.getInstance().update(listOf(ByRule("invalid-assignment", "detects invalid assignments", "error", "stable",
            "# invalid-assignment\n\nDefault level: error\n\n## What it does\n\nChecks for assignments where the type is not [assignable to] it.\n\n[assignable to]: https://typing.python.org/")))
        ByRuleInspections.getInstance().installEverywhere()
        val description = InspectionProjectProfileManager.getInstance(fixture.project).currentProfile
            .getInspectionTool("ByRule_invalid-assignment", fixture.project)!!.loadDescription()!!
        assertTrue("<h2>What it does</h2>" in description && "href=\"https://typing.python.org/\"" in description, description)
    }

    @Test
    fun `a by with no documentation, in another project, keeps the documentation a newer one gave`() = onEdt {
        // as a by of 0.0.9 in one project and one of November, without `documentation`, in another
        val documented = ByRule("invalid-assignment", "detects invalid assignments", "error", "stable", "# invalid-assignment\n\n## What it does\n\nChecks.")
        ByRuleInspections.getInstance().update(listOf(documented))
        ByRuleInspections.getInstance().update(listOf(documented.copy(documentation = null), ByRule("new-rule", "a rule only the older has", "warn", "stable")))
        assertEquals(documented.documentation, ByRuleInspections.getInstance().rules.single { it.name == "invalid-assignment" }.documentation)
        // what the older by says of the rest stands
        assertEquals(listOf("invalid-assignment", "new-rule"), ByRuleInspections.getInstance().rules.map { it.name })
        ByRuleInspections.getInstance().installEverywhere()
        val description = InspectionProjectProfileManager.getInstance(fixture.project).currentProfile
            .getInspectionTool("ByRule_invalid-assignment", fixture.project)!!.loadDescription()!!
        assertTrue("<h2>What it does</h2>" in description, description)
    }

    @Test
    fun `a buff with no documentation keeps the documentation a newer one gave`() = onEdt {
        val linters = listOf(BuffLinter("F", "Pyflakes"))
        val documented = BuffRule("F401", "unused-import", "Pyflakes", "`{name}` imported but unused", documentation = "# unused-import (F401)\n\n## What it does")
        ByRuleInspections.getInstance().updateBuff(listOf(documented), linters)
        ByRuleInspections.getInstance().updateBuff(listOf(documented.copy(documentation = null)), linters)
        assertEquals(documented.documentation, ByRuleInspections.getInstance().buffRules.single().documentation)
    }

    @Test
    fun `only buff rules the profile switches on or off are sent to buff, a severity is not`() = onEdt {
        ByRuleInspections.getInstance().updateBuff(buffRules, linters)
        ByRuleInspections.getInstance().installEverywhere()
        val profile = InspectionProjectProfileManager.getInstance(fixture.project).currentProfile
        val inspected = ByRuleInspections.getInstance().inspected()
        assertTrue(ByRuleLevels.buffSelection(profile, inspected).isEmpty())
        val unused = HighlightDisplayKey.find("BuffRule_F401")!!
        try {
            profile.setToolEnabled("BuffRule_B006", true, fixture.project)
            profile.setToolEnabled("BuffRule_F401", false, fixture.project)
            assertEquals(ByRuleLevels.BuffSelection(listOf("B006"), listOf("F401")), ByRuleLevels.buffSelection(profile, inspected))
            profile.setToolEnabled("BuffRule_F401", true, fixture.project)
            profile.setErrorLevel(unused, HighlightDisplayLevel.ERROR, fixture.project)
            assertEquals(ByRuleLevels.BuffSelection(listOf("B006"), emptyList()), ByRuleLevels.buffSelection(profile, inspected))
            val file = fixture.configureByText("a.by", "x = 1\n")
            assertEquals(ByRuleLevels.Drawn.At(HighlightSeverity.ERROR, unused), ByRuleLevels.forDiagnostic(fixture.project, RuleOwner.BUFF, "F401", file))
        } finally {
            profile.setToolEnabled("BuffRule_B006", false, fixture.project)
            profile.setErrorLevel(unused, HighlightDisplayLevel.WARNING, fixture.project)
        }
    }

    @Test
    fun `a code that is none of by's rules is no rule to explain`() = onEdt {
        ByRuleInspections.getInstance().update(rules)
        assertTrue(ByRuleInspections.getInstance().mayBeRule(RuleOwner.BY, "unresolved-reference"))
        // what `by` marks a stale api.lock with
        assertFalse(ByRuleInspections.getInstance().mayBeRule(RuleOwner.BY, "stale-api-lock"))
    }

    @Test
    fun `each rule is an inspection at its default level, ignored ones switched off`() = onEdt {
        val profile = profile()
        val tool = profile.getInspectionTool("ByRule_unresolved-reference", fixture.project)
        assertNotNull(tool)
        assertEquals("unresolved-reference", tool!!.displayName)
        assertEquals(listOf("basedpython", "by rules"), tool.groupPath.toList())
        assertTrue(tool.loadDescription()!!.contains("Detects references to names that are not defined"))
        assertEquals(HighlightDisplayLevel.ERROR, profile.getErrorLevel(HighlightDisplayKey.find("ByRule_unresolved-reference")!!, null as com.intellij.psi.PsiElement?))
        assertTrue(profile.isToolEnabled(HighlightDisplayKey.find("ByRule_possibly-unresolved-reference")))
        assertFalse(profile.isToolEnabled(HighlightDisplayKey.find("ByRule_unused-ignore-comment")))
        assertEquals("unused-ignore-comment (preview)", profile.getInspectionTool("ByRule_unused-ignore-comment", fixture.project)!!.displayName)
    }

    @Test
    fun `a rule's inspection copies as the same rule, as every settings page and scope copies it`() = onEdt {
        // a copy of a wrapper made from a tool instantiates the tool's class with no arguments, which a rule's inspection has not got
        val copy = profile().getInspectionTool("ByRule_unresolved-reference", fixture.project)!!.createCopy()
        assertEquals("ByRule_unresolved-reference", copy.tool.shortName)
        assertEquals("unresolved-reference", copy.tool.displayName)
    }

    /**
     * A wrapper made from the tool alone puts the tool's class in `InspectionToolRegistrar`'s cache of
     * tools with no extension, which nothing the plugin can reach clears, so it kept the plugin's class
     * loader after an unload.
     */
    @Test
    fun `a rule's inspection is described by an extension, so the registrar never caches its class`() = onEdt {
        val tool = profile().getInspectionTool("ByRule_unresolved-reference", fixture.project)!!
        assertTrue(tool.extension is ByRuleInspectionEP)
        assertEquals(HighlightDisplayLevel.ERROR, tool.defaultLevel)
        assertTrue(tool.tool is ByRuleInspection)
        val registrar = com.intellij.codeInspection.ex.InspectionToolRegistrar.getInstance()
        val cache = registrar.javaClass.getDeclaredField("inconsistentInspectionNameCache").apply { isAccessible = true }.get(registrar) as Map<*, *>
        assertFalse(ByRuleInspection::class.java in cache.keys)
    }

    @Test
    fun `only what the profile changes is told to by, and drawn its way`() = onEdt {
        val profile = profile()
        val file = fixture.configureByText("a.by", "x = 1\n")
        assertEquals(emptyMap<String, String>(), ByRuleLevels.overrides(profile, rules), "a profile as it comes leaves every rule to the project's configuration")
        assertEquals(ByRuleLevels.Drawn.AsReported, ByRuleLevels.forDiagnostic(fixture.project, RuleOwner.BY, "unresolved-reference", file))

        val unresolved = HighlightDisplayKey.find("ByRule_unresolved-reference")!!
        val unused = HighlightDisplayKey.find("ByRule_unused-ignore-comment")!!
        val possibly = HighlightDisplayKey.find("ByRule_possibly-unresolved-reference")!!
        try {
            profile.setErrorLevel(unresolved, HighlightDisplayLevel.WEAK_WARNING, fixture.project)
            profile.setToolEnabled(unused.shortName, true, fixture.project)
            profile.setToolEnabled(possibly.shortName, false, fixture.project)

            assertEquals(
                mapOf("unresolved-reference" to "warn", "unused-ignore-comment" to "warn", "possibly-unresolved-reference" to "ignore"),
                ByRuleLevels.overrides(profile, rules),
            )
            assertEquals(ByRuleLevels.Drawn.At(HighlightSeverity.WEAK_WARNING, unresolved), ByRuleLevels.forDiagnostic(fixture.project, RuleOwner.BY, "unresolved-reference", file))
            assertEquals(ByRuleLevels.Drawn.Hidden, ByRuleLevels.forDiagnostic(fixture.project, RuleOwner.BY, "possibly-unresolved-reference", file))
            assertEquals(ByRuleLevels.Drawn.AsReported, ByRuleLevels.forDiagnostic(fixture.project, RuleOwner.BY, "not-a-rule", file))
        } finally {
            profile.setErrorLevel(unresolved, HighlightDisplayLevel.ERROR, fixture.project)
            profile.setToolEnabled(unused.shortName, false, fixture.project)
            profile.setToolEnabled(possibly.shortName, true, fixture.project)
        }
    }

    /**
     * A profile writes out each tool that differs from the platform's base profile's, and one the base
     * profile has not got differs, so every profile wrote every rule into its file at its default level.
     * The fixture's profile has no base profile, and no profile initializes in a test unless asked, so
     * this makes one as the platform makes `Project Default`.
     */
    @Test
    fun `a profile writes only the rules it changes into its file, and drops the defaults an older plugin wrote`() = onEdt {
        ByRuleInspections.getInstance().update(rules)
        val manager = ProjectInspectionProfileManager.getInstance(fixture.project)
        val profile = InspectionProfileImpl("Rules Probe", InspectionToolRegistrar.getInstance(), manager)
        InspectionProfileImpl.INIT_INSPECTIONS = true
        try {
            profile.readExternal(JDOMUtil.load(
                """
                <profile version="1.0">
                  <option name="myName" value="Rules Probe" />
                  <inspection_tool class="ByRule_unresolved-reference" enabled="true" level="ERROR" enabled_by_default="true" />
                  <inspection_tool class="ByRule_possibly-unresolved-reference" enabled="false" level="WARNING" enabled_by_default="false" />
                  <inspection_tool class="ByRule_unused-ignore-comment" enabled="false" level="WARNING" enabled_by_default="false" />
                </profile>
                """.trimIndent(),
            ))
            manager.addProfile(profile)
            ByRuleInspections.getInstance().install(manager, fixture.project)

            assertTrue(profile.isToolEnabled(HighlightDisplayKey.find("ByRule_unresolved-reference")))
            assertFalse(profile.isToolEnabled(HighlightDisplayKey.find("ByRule_possibly-unresolved-reference")))
            val written = JDOMUtil.write(profile.writeScheme()).lines().map { it.trim() }.filter { it.startsWith("<inspection_tool") }
            assertEquals(
                listOf("""<inspection_tool class="ByRule_possibly-unresolved-reference" enabled="false" level="WARNING" enabled_by_default="false" />"""),
                written,
            )
        } finally {
            manager.deleteProfile(profile)
            InspectionProfileImpl.INIT_INSPECTIONS = false
        }
    }

    @Test
    fun `the rules come out of the base profile with the plugin`() = onEdt {
        val base = InspectionProfileImpl.BASE_PROFILE.get()
        profile()
        assertNotNull(base.getToolsOrNull("ByRule_unresolved-reference", null))
        try {
            ByRuleInspections.getInstance().dispose()
            assertEquals(null, base.getToolsOrNull("ByRule_unresolved-reference", null))
        } finally {
            ByRuleInspections.getInstance().installEverywhere()
        }
    }
}
