package dev.basedpython.pycharm.project

import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.markdown.utils.doc.DocMarkdownToHtmlConverter
import com.intellij.model.Pointer
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.concurrency.annotations.RequiresReadLock
import dev.basedpython.pycharm.inspections.rules.ByRuleInspections
import dev.basedpython.pycharm.lang.dialect.BasedPythonProjectDetector
import dev.basedpython.pycharm.lsp.ext.BuffConfigOption
import dev.basedpython.pycharm.util.BasedPythonBundle
import org.toml.lang.TomlLanguage
import org.toml.lang.psi.TomlKey
import org.toml.lang.psi.TomlKeySegment
import org.toml.lang.psi.TomlKeyValue
import org.toml.lang.psi.TomlLiteral
import org.toml.lang.psi.TomlTableHeader

/**
 * Quick Documentation in `pyproject.toml`, `ruff.toml` and `.ruff.toml` for what `buff` and `by` read
 * there: an option of `buff`'s (`line-length`, `lint.select`) or a section (`[tool.ruff.lint.isort]`)
 * by what `buff config` says of it, with its type, default and example; a rule selector in a value
 * (`"F401"`, `"B"`) by the rule's documentation or the linter's name; and a key of
 * `[tool.basedpython.rules]` by `by`'s documentation of that rule.
 *
 * All of it is the servers' ([BuffConfigOptions], [ByRuleInspections]); only the markdown becomes
 * HTML here, through the converter the platform's LSP hover uses.
 *
 * A documentation target, as PyCharm's Ruff plugin gives one for an option or a code of a stock
 * ruff's (`RuffConfigOptionDocumentationProvider`, `RuffErrorCodeDocumentationProvider`): the
 * platform shows every provider's target, so where both answer, `line-length` among them, the popup
 * opens on this one, first in the order, and its switcher offers the Ruff plugin's. Not a
 * `lang.documentationProvider`, which is obsolete API, and which the platform asks only where no
 * target provider answers, so the Ruff plugin's text alone showed for `line-length` (measured in
 * PyCharm 263.9005.27).
 */
internal class PyprojectDocumentationTargetProvider : DocumentationTargetProvider {

    override fun documentationTargets(file: PsiFile, offset: Int): List<DocumentationTarget> {
        if (!BuffConfigPlace.isConfigFile(file)) return emptyList()
        // as completion: buff reads `[tool.ruff]` only in a project with basedpython in it
        if (!BasedPythonProjectDetector.hasBasedPython(file.project)) return emptyList()
        // the caret may sit just after the word, on the `=` or the closing quote
        val element = documented(file, offset) ?: documented(file, offset - 1) ?: return emptyList()
        return listOf(PyprojectDocumentationTarget(element))
    }

    /** The key segment or string at [offset] that [PyprojectDocumentation] documents. */
    private fun documented(file: PsiFile, offset: Int): PsiElement? {
        val leaf = file.findElementAt(offset) ?: return null
        val element = PsiTreeUtil.getParentOfType(leaf, TomlKeySegment::class.java, false)
            ?: PsiTreeUtil.getParentOfType(leaf, TomlLiteral::class.java, false)
            ?: return null
        return element.takeIf { PyprojectDocumentation.html(it) != null }
    }
}

/** A key segment or rule selector of a configuration file, documented by [PyprojectDocumentation]. */
internal class PyprojectDocumentationTarget(private val element: PsiElement) : DocumentationTarget {

    override fun createPointer(): Pointer<out DocumentationTarget> {
        val pointer = SmartPointerManager.createPointer(element)
        return Pointer { pointer.element?.let(::PyprojectDocumentationTarget) }
    }

    override fun computePresentation(): TargetPresentation {
        val name: @NlsSafe String = (element as? TomlKeySegment)?.name ?: StringUtil.unquoteString(element.text.trim())
        return TargetPresentation.builder(name).presentation()
    }

    override fun computeDocumentation(): DocumentationResult? = html()?.let { DocumentationResult.documentation(it) }

    @RequiresReadLock
    fun html(): String? = PyprojectDocumentation.html(element)
}

/** What a key segment or a rule selector of a configuration file is documented with, as HTML. */
internal object PyprojectDocumentation {

    @RequiresReadLock
    fun html(element: PsiElement): String? = when (element) {
        is TomlKeySegment -> keyDoc(element)
        is TomlLiteral -> selectorDoc(element)
        else -> null
    }

    /** A header's segment documents the table it names so far; a key's, the option it names. */
    private fun keyDoc(segment: TomlKeySegment): String? {
        val key = segment.parent as? TomlKey ?: return null
        val upTo = key.segments.takeWhile { it != segment }.map { it.name.orEmpty() } + segment.name.orEmpty()
        val file = segment.containingFile
        if (key.parent is TomlTableHeader) {
            val place = BuffConfigPlace.ofTable(file, upTo.joinToString(".")) as? BuffConfigPlace.Buff ?: return null
            return BuffConfigOptions.getInstance().options()[place.table]?.let { optionDoc(segment, it) }
        }
        if (key.parent !is TomlKeyValue) return null
        return when (val place = BuffConfigPlace.of(segment) ?: return null) {
            is BuffConfigPlace.Buff -> BuffConfigOptions.getInstance().options()[BuffConfigPlace.optionName(place.table, upTo.joinToString("."))]?.let { optionDoc(segment, it) }
            BuffConfigPlace.ByRules -> ByRuleInspections.getInstance().rules.firstOrNull { it.name == upTo.joinToString(".") }
                ?.documentation?.let { markdown(segment, it) }
        }
    }

    /** A string in a value that takes rule selectors: a rule's code, a linter's or a category's prefix. */
    private fun selectorDoc(literal: TomlLiteral): String? {
        val place = BuffConfigPlace.of(literal) as? BuffConfigPlace.Buff ?: return null
        val keyValue = BuffConfigPlace.valueOf(literal) ?: return null
        val options = BuffConfigOptions.getInstance().options()
        val option = options[BuffConfigPlace.optionName(place.table, keyValue.key.dottedName())] ?: options[place.table]
        if (option?.takesRuleSelectors != true) return null
        val selector = StringUtil.unquoteString(literal.text.trim(), literal.text.trim().firstOrNull() ?: '"')
        val rules = ByRuleInspections.getInstance()
        rules.buffRules.firstOrNull { it.code == selector }?.documentation?.let { return markdown(literal, it) }
        for (linter in rules.buffLinters) {
            if (linter.prefix == selector) return definition(selector, linter.name, linter.url)
            linter.categories.orEmpty().firstOrNull { it.prefix == selector }?.let { return definition(selector, "${linter.name}: ${it.name}") }
        }
        return null
    }

    private fun optionDoc(context: PsiElement, option: BuffConfigOption): String = buildString {
        append(DocumentationMarkup.DEFINITION_START).append(StringUtil.escapeXmlEntities(option.name))
        option.valueType?.let { append(": ").append(StringUtil.escapeXmlEntities(it)) }
        append(DocumentationMarkup.DEFINITION_END)
        append(DocumentationMarkup.CONTENT_START)
        option.deprecated?.let { deprecated ->
            val title = deprecated.since?.let { BasedPythonBundle.message("pyproject.doc.deprecatedSince", StringUtil.escapeXmlEntities(it)) }
                ?: BasedPythonBundle.message("pyproject.doc.deprecated")
            append("<p><b>").append(title).append("</b>")
            deprecated.message?.let { append(": ").append(StringUtil.escapeXmlEntities(it)) }
            append("</p>")
        }
        option.doc?.let { append(DocMarkdownToHtmlConverter.convert(context.project, it, TomlLanguage)) }
        append(DocumentationMarkup.CONTENT_END)
        if (option.default != null || option.example != null) {
            append(DocumentationMarkup.SECTIONS_START)
            option.default?.let { section(BasedPythonBundle.message("pyproject.doc.default"), "<code>${StringUtil.escapeXmlEntities(it)}</code>") }
            option.example?.let { section(BasedPythonBundle.message("pyproject.doc.example"), DocMarkdownToHtmlConverter.convert(context.project, tomlBlock(it), TomlLanguage)) }
            append(DocumentationMarkup.SECTIONS_END)
        }
    }

    /** [toml] as a fenced block of markdown, highlighted as TOML when converted. */
    private fun tomlBlock(toml: String): @NlsSafe String = buildString {
        append("```toml\n").append(toml).append("\n```")
    }

    private fun StringBuilder.section(title: String, html: String) {
        append(DocumentationMarkup.SECTION_HEADER_START).append(title).append(DocumentationMarkup.SECTION_SEPARATOR)
        append(html).append(DocumentationMarkup.SECTION_END)
    }

    private fun markdown(context: PsiElement, markdown: String): String =
        DocumentationMarkup.CONTENT_START + DocMarkdownToHtmlConverter.convert(context.project, markdown) + DocumentationMarkup.CONTENT_END

    /** [name] defined as [text], which links to [url] where there is one, as a linter's project page. */
    private fun definition(name: String, text: String, url: String? = null): String {
        val escaped = StringUtil.escapeXmlEntities(text)
        val content = url?.let { "<a href=\"${StringUtil.escapeXmlEntities(it)}\">$escaped</a>" } ?: escaped
        return DocumentationMarkup.DEFINITION_START + StringUtil.escapeXmlEntities(name) + DocumentationMarkup.DEFINITION_END +
            DocumentationMarkup.CONTENT_START + content + DocumentationMarkup.CONTENT_END
    }
}
