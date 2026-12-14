package dev.basedpython.pycharm.lsp.diagnostics

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.ShowIntentionsPass
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.LanguageAnnotators
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.inspections.rules.ByRuleInspections
import dev.basedpython.pycharm.inspections.rules.RuleOwner
import dev.basedpython.pycharm.lsp.ext.BuffLinter
import dev.basedpython.pycharm.lsp.ext.BuffRule
import dev.basedpython.pycharm.lang.BasedPythonLanguage
import dev.basedpython.pycharm.lsp.ext.ByRule
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Alt+Enter on a diagnostic of one of `by`'s rules leads to the rule's inspection as it leads to any
 * inspection's: an *Inspection 'rule' options* entry where the server sent no fix, and the options
 * under each fix it sent; never under *Explain rule*, where the platform's *Fix all* would explain
 * the rule once for each of its problems.
 */
@TestFixtures
class ByRuleOptionsTest {

    private val fixture by codeInsightFixture()

    /** The application's rules, which a test's would otherwise stay as for every test after it; read once the application is up. */
    private lateinit var rulesBefore: ByRuleInspections.State

    @BeforeEach
    fun keepRules() {
        rulesBefore = ByRuleInspections.getInstance().state
    }

    @AfterEach
    fun restoreRules() {
        ByRuleInspections.getInstance().loadState(rulesBefore)
    }

    /** A server fix, as the language server client hands one over. */
    private object ServerFix : IntentionAction {
        override fun getText() = "Ignore this diagnostic"
        override fun getFamilyName() = text
        override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?) = true
        override fun invoke(project: Project, editor: Editor?, file: PsiFile?) = Unit
        override fun startInWriteAction() = false
    }

    /** Made again by its no-argument constructor, as the platform makes every annotator, so the fixes are [Companion.fixes]. */
    class OneDiagnostic : Annotator {
        override fun annotate(element: PsiElement, holder: AnnotationHolder) {
            if (element !is PsiFile) return
            val diagnostic = Diagnostic(Range(Position(0, 0), Position(0, 1)), "message").apply {
                severity = DiagnosticSeverity.Error
                code = Either.forLeft(Companion.code)
            }
            ByDiagnosticsSupport(owner).createAnnotation(holder, diagnostic, TextRange(0, 1), fixes)
        }
    }

    private companion object {
        @Volatile
        var fixes: List<IntentionAction> = emptyList()

        @Volatile
        var owner: RuleOwner = RuleOwner.BY

        @Volatile
        var code: String = "invalid-assignment"
    }

    /**
     * Each Alt+Enter entry's text, and the texts of the options under it. A fix with no inspection of
     * its own is given the options of the platform's *Annotator* inspection, as every annotator's is,
     * which no test here is about.
     */
    private fun menu(fixes: List<IntentionAction>): Map<String, List<String>> {
        ByRuleInspections.getInstance().update(listOf(ByRule("invalid-assignment", "detects invalid assignments", "error", "stable")))
        ByRuleInspections.getInstance().installEverywhere()
        Companion.fixes = fixes
        val disposable = Disposer.newDisposable()
        try {
            LanguageAnnotators.INSTANCE.addExplicitExtension(BasedPythonLanguage, OneDiagnostic(), disposable)
            fixture.configureByText("a.by", "<caret>x = 1\n")
            fixture.doHighlighting()
            val actions = ShowIntentionsPass.getActionsToShow(fixture.editor, fixture.file)
            val all: List<HighlightInfo.IntentionActionDescriptor> =
                actions.errorFixesToShow + actions.inspectionFixesToShow + actions.intentionsToShow
            return all.associate { d -> d.action.text to d.getOptions(fixture.file, fixture.editor).map { it.text } }
        } finally {
            Disposer.dispose(disposable)
            Companion.fixes = emptyList()
        }
    }

    @Test
    fun `with no fix from the server, the rule's options are an entry of their own`() = onEdt {
        val menu = menu(emptyList())
        val options = menu["Inspection 'invalid-assignment' options"]
        assertTrue(options != null && "Edit inspection profile setting" in options && "Disable inspection" in options, menu.toString())
        assertNoRuleOptions(menu.getValue("Explain rule invalid-assignment"))
    }

    /** Explain is not the rule's fix: no *Fix all* of the rule's problems, which would explain the rule once for each. */
    private fun assertNoRuleOptions(options: List<String>) {
        assertTrue(options.none { "invalid-assignment" in it || "F401" in it }, options.toString())
    }

    @Test
    fun `a fix from the server carries the rule's options, and there is no entry of their own`() = onEdt {
        val menu = menu(listOf(ServerFix))
        assertTrue(menu.getValue("Ignore this diagnostic").contains("Edit inspection profile setting"), menu.toString())
        assertTrue("Inspection 'invalid-assignment' options" !in menu, menu.toString())
        assertNoRuleOptions(menu.getValue("Explain rule invalid-assignment"))
    }

    /** `buff`'s diagnostics are matched to `buff`'s rules: with `by`'s alone, `F401` was no rule, and offered no explanation. */
    @Test
    fun `a diagnostic of buff's is explained, and leads to its rule's inspection`() = onEdt {
        ByRuleInspections.getInstance().updateBuff(listOf(BuffRule("F401", "unused-import", "F", "unused", "sometimes", "stable", true)), listOf(BuffLinter("F", "Pyflakes")))
        owner = RuleOwner.BUFF
        code = "F401"
        try {
            val menu = menu(emptyList())
            assertNoRuleOptions(menu.getValue("Explain rule F401"))
            assertTrue(menu["Inspection 'unused-import (F401)' options"]?.contains("Edit inspection profile setting") == true, menu.toString())
        } finally {
            owner = RuleOwner.BY
            code = "invalid-assignment"
        }
    }
}
