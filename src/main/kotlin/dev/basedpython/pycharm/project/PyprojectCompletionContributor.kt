package dev.basedpython.pycharm.project

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.patterns.PlatformPatterns
import com.intellij.patterns.PlatformPatterns.psiFile
import com.intellij.patterns.StandardPatterns
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ProcessingContext
import dev.basedpython.pycharm.inspections.rules.ByRuleInspections
import dev.basedpython.pycharm.lang.dialect.BasedPythonProjectDetector
import dev.basedpython.pycharm.util.BasedPythonBundle
import org.toml.lang.psi.TomlTableHeader

/**
 * Completion in `pyproject.toml`, `ruff.toml` and `.ruff.toml` for the configuration `buff` and `by`
 * read: each of `buff`'s tables is offered its own options, a value its option's choices, a rule
 * selector every rule, linter and category `buff` has, and `[tool.basedpython.rules]` each of `by`'s
 * rules and its levels.
 *
 * All of it is the servers': the options are `buff/configOptions`' ([BuffConfigOptions]), the rules
 * and linters `buff/rules`' and `buff/linters'`, and `by`'s rules `by/rules`' ([ByRuleInspections]).
 * This used to offer keys copied from the fork's `ruff.schema.json` and fifteen rule prefixes, which
 * went out of date as the fork added options and missed every code (`F401`) and most linters.
 *
 * Nothing is offered in a table neither tool reads: offering every key everywhere suggested
 * `quote-style` under `[project]` and under `[tool.ruff]`, where `buff` rejects it as an unknown field.
 * Registered for TOML only: the PSI is what says which table the caret is in.
 *
 * Only in a project with basedpython in it, where `buff` is what reads `[tool.ruff]`, and there it
 * runs first and has the last word in `buff`'s tables. PyCharm's Ruff plugin completes the same
 * places from a stock ruff's `ruff config` and `ruff rule --all`, and ends the completion where it
 * answers (`RuffConfigOptionCompletionContributor`, `RuffErrorCodeCompletionContributor`, ahead of
 * this in the order): in PyCharm 263.9005 this offered nothing on an empty line of `[tool.ruff.lint]`
 * and no code of `buff`'s own, as `BY001`, in `select` (measured in the sandbox). Elsewhere a header
 * is still completed by the others, the schema's `[tool.poetry]` and the like.
 */
class PyprojectCompletionContributor : CompletionContributor() {

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement().inFile(psiFile().withName(StandardPatterns.string().oneOf("pyproject.toml", "ruff.toml", ".ruff.toml"))),
            PyprojectKeyProvider,
        )
    }

    internal object PyprojectKeyProvider : CompletionProvider<CompletionParameters>() {

        /** Tables of `pyproject.toml` that are neither tool's, offered inside a `[...]` header beside theirs. */
        private val OTHER_TABLES = listOf("project", "build-system", "dependency-groups", "tool.basedpython", BuffConfigPlace.BY_RULES, "tool.uv")

        /** `by`'s levels, the values of `[tool.basedpython.rules]`. */
        private val BY_LEVELS = listOf("ignore", "warn", "error")

        override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
            val position = parameters.position
            val file = parameters.originalFile

            if (!BasedPythonProjectDetector.hasBasedPython(file.project)) return

            PsiTreeUtil.getParentOfType(position, TomlTableHeader::class.java)?.let { header ->
                val typed = file.text.substring(header.textRange.startOffset, parameters.offset).removePrefix("[").trimStart()
                val ruffToml = BuffConfigPlace.isRuffToml(file)
                val tables = result.withPrefixMatcher(typed)
                for ((table, doc) in tables(ruffToml)) {
                    tables.addElement(LookupElementBuilder.create(table).withBoldness(true).withTypeText(BasedPythonBundle.message("pyproject.completion.table")).withTailText(doc?.let { "  " + firstLine(it) }, true))
                }
                if (ruffToml || typed.startsWith(BuffConfigPlace.TOOL_RUFF)) result.stopHere()
                return
            }

            val place = BuffConfigPlace.of(position) ?: return
            // buff's tables and by's are this contributor's to complete, even where it offers nothing
            result.stopHere()
            val keyValue = BuffConfigPlace.valueOf(position)
            // With nothing typed after `=` there is no value element yet, and the completion placeholder
            // parses as the start of another key; the line says it is a value.
            val text = file.text
            val line = text.substring(text.lastIndexOf('\n', parameters.offset - 1) + 1, parameters.offset)
            val key = keyValue?.key?.dottedName() ?: line.takeIf { '=' in it }?.substringBefore('=')?.trim()
            if (key != null) return values(place, key, position, result)
            keys(place, result)
        }

        /** Every table either tool reads that a header may name, with its documentation. */
        private fun tables(ruffToml: Boolean): List<Pair<String, String?>> {
            val sections = BuffConfigOptions.getInstance().options().values.filter { it.kind == BuffConfigOptions.SECTION && it.deprecated == null }
            if (ruffToml) return sections.map { it.name to it.doc }
            return listOf(BuffConfigPlace.TOOL_RUFF to null) +
                sections.map { "${BuffConfigPlace.TOOL_RUFF}.${it.name}" to it.doc } +
                OTHER_TABLES.map { it to null }
        }

        private fun keys(place: BuffConfigPlace, result: CompletionResultSet) {
            when (place) {
                is BuffConfigPlace.Buff -> {
                    val prefix = if (place.table.isEmpty()) "" else place.table + "."
                    for (option in BuffConfigOptions.getInstance().options().values) {
                        if (option.kind != BuffConfigOptions.FIELD || option.deprecated != null) continue
                        if (!option.name.startsWith(prefix)) continue
                        val key = option.name.removePrefix(prefix)
                        if ('.' in key) continue
                        result.addElement(keyElement(key, option.valueType, option.doc))
                    }
                }
                BuffConfigPlace.ByRules -> for (rule in ByRuleInspections.getInstance().rules) {
                    result.addElement(keyElement(rule.name, rule.defaultLevel, rule.summary))
                }
            }
        }

        private fun values(place: BuffConfigPlace, key: String, position: PsiElement, result: CompletionResultSet) {
            val quoted = position.text.firstOrNull() == '"' || position.text.firstOrNull() == '\''
            when (place) {
                BuffConfigPlace.ByRules -> BY_LEVELS.forEach { result.addElement(value(it, quoted, BasedPythonBundle.message("pyproject.completion.level"))) }
                is BuffConfigPlace.Buff -> {
                    val options = BuffConfigOptions.getInstance().options()
                    val option = options[BuffConfigPlace.optionName(place.table, key)]
                    // each value of a table like `[tool.ruff.lint.per-file-ignores]` is the table's option's
                    val table = options[place.table]
                    when {
                        option?.takesRuleSelectors == true || (option == null && table?.takesRuleSelectors == true) -> selectors(quoted, result)
                        option != null && option.valueType == "bool" -> option.choices.forEach { result.addElement(LookupElementBuilder.create(it).withTypeText("bool")) }
                        option != null -> option.choices.forEach { result.addElement(value(it, quoted, key)) }
                    }
                }
            }
        }

        /** Every rule selector: `ALL`, each linter's prefix and its categories', and each rule's code. */
        private fun selectors(quoted: Boolean, result: CompletionResultSet) {
            val rules = ByRuleInspections.getInstance()
            result.addElement(value("ALL", quoted, BasedPythonBundle.message("pyproject.completion.allRules")))
            for (linter in rules.buffLinters) {
                if (linter.prefix.isNotEmpty()) result.addElement(value(linter.prefix, quoted, linter.name))
                for (category in linter.categories.orEmpty()) result.addElement(value(category.prefix, quoted, "${linter.name}: ${category.name}"))
            }
            for (rule in rules.buffRules) result.addElement(value(rule.code, quoted, rule.name))
        }

        private fun keyElement(key: String, typeText: String?, doc: String?) =
            LookupElementBuilder.create(key)
                .withTypeText(typeText)
                .withTailText(doc?.let { "  " + firstLine(it) }, true)
                .withInsertHandler { ctx, _ ->
                    ctx.document.insertString(ctx.tailOffset, " = ")
                    ctx.editor.caretModel.moveToOffset(ctx.tailOffset)
                }

        /** [value] as a TOML string: bare inside one already open, quoted where there is none yet. */
        private fun value(value: String, inString: Boolean, typeText: String) =
            (if (inString) LookupElementBuilder.create(value) else LookupElementBuilder.create("\"$value\"").withPresentableText(value).withLookupString(value))
                .withTypeText(typeText)

        /** The first sentence of a documentation, for a lookup's tail, with its markdown backticks dropped. */
        private fun firstLine(doc: String): String =
            doc.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty()
                .substringBefore(". ").removeSuffix(".").replace("`", "").take(80)
    }
}
