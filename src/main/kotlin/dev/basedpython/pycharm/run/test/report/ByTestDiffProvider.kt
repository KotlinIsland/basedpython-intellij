package dev.basedpython.pycharm.run.test.report

import com.intellij.execution.testframework.actions.TestDiffProvider
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLanguageInjectionHost

/**
 * Accept Actual in the platform's own diff of a failed `==` of a `by` run: the platform asks the
 * provider of the language the test's location is in for its expected value's element, by the
 * failure's text and its expected value alone, and where it gets one it makes the diff's expected side
 * editable, shows the element's value there, and hands each edit of it back here. So a change applied
 * from the actual side, or typed, is written into the test ([ByAcceptActual]); where it gets none the
 * diff stays read-only, as for every run this plugin's reports are not of.
 *
 * Only of a string written over a string literal ([ByAcceptActual.expectedOf]): the diff's sides are
 * `by`'s text of the values, which of any other value is `pprint`'s, not python, and what an edit of it
 * hands back is that text. Its diff stays read-only, and the card's Accept Actual writes the value as
 * `by` wrote it as a literal.
 *
 * Registered for basedpython, a `.by` and a `.py` basedpython owns, and, where the Python plugin is,
 * for Python, a `.py` it owns: it reads nothing of either language but the literal's own escaping.
 */
internal class ByTestDiffProvider : TestDiffProvider {

    override fun findExpected(project: Project, stackTrace: String, expected: String): PsiElement? =
        ByAcceptActual.getInstance(project).expectedOf(stackTrace, expected)?.literal

    override fun getExpectedValue(element: PsiElement): String =
        (element as? PsiLanguageInjectionHost)?.let { ByAcceptActual.valueOf(it) } ?: super.getExpectedValue(element)

    override fun updateExpected(element: PsiElement, actual: String) {
        ByAcceptActual.getInstance(element.project).update(element, actual)
    }
}
