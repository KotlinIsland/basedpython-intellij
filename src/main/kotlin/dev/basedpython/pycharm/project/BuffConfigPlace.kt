package dev.basedpython.pycharm.project

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import org.toml.lang.psi.TomlArrayTable
import org.toml.lang.psi.TomlHeaderOwner
import org.toml.lang.psi.TomlKey
import org.toml.lang.psi.TomlKeyValue

/**
 * Where in a configuration `buff` or `by` reads an element of a TOML file is: which file it is, and
 * the table it is in, named from the top of the tool's configuration.
 *
 * `buff` reads `[tool.ruff]` of a `pyproject.toml` and the whole of a `ruff.toml` or `.ruff.toml`, so
 * `[tool.ruff.lint]` there and `[lint]` here are the same table, `lint`, and `buff/configOptions` names
 * its options from that top (`lint.select`). `by` reads `[tool.basedpython]` of a `pyproject.toml`.
 */
internal sealed interface BuffConfigPlace {

    /** In `buff`'s configuration, in [table] (`""` for its top, `lint`, `lint.isort`). */
    data class Buff(val table: String) : BuffConfigPlace

    /** In `[tool.basedpython.rules]`, where each key is one of `by`'s rules. */
    data object ByRules : BuffConfigPlace

    companion object {
        private const val PYPROJECT = "pyproject.toml"
        private val RUFF_TOMLS = setOf("ruff.toml", ".ruff.toml")
        const val TOOL_RUFF = "tool.ruff"
        const val BY_RULES = "tool.basedpython.rules"

        /** Whether [file] is one `buff` or `by` reads its configuration from. */
        fun isConfigFile(file: PsiFile): Boolean = file.name == PYPROJECT || file.name in RUFF_TOMLS

        /** Whether [file] is `buff`'s alone, where the whole file is its configuration. */
        fun isRuffToml(file: PsiFile): Boolean = file.name in RUFF_TOMLS

        /** The place of a key or value at [element], or null outside every table either tool reads. */
        fun of(element: PsiElement): BuffConfigPlace? {
            val file = element.containingFile?.originalFile ?: return null
            if (!isConfigFile(file)) return null
            val owner = PsiTreeUtil.getParentOfType(element, TomlHeaderOwner::class.java)
            if (owner is TomlArrayTable) return null
            val table = owner?.header?.key?.dottedName()
            return ofTable(file, table)
        }

        /** The place of the table named [table] in [file], `null` for the keys above every header. */
        fun ofTable(file: PsiFile, table: String?): BuffConfigPlace? {
            if (isRuffToml(file)) return Buff(table.orEmpty())
            return when {
                table == TOOL_RUFF -> Buff("")
                table != null && table.startsWith("$TOOL_RUFF.") -> Buff(table.removePrefix("$TOOL_RUFF."))
                table == BY_RULES -> ByRules
                else -> null
            }
        }

        /** The option a key of [table] names, its dotted name: `lint` and `select` are `lint.select`. */
        fun optionName(table: String, key: String): String = if (table.isEmpty()) key else "$table.$key"

        /** The key-value [element] is in the value of, and the key it is the value of; null outside every value. */
        fun valueOf(element: PsiElement): TomlKeyValue? {
            val keyValue = PsiTreeUtil.getParentOfType(element, TomlKeyValue::class.java) ?: return null
            val value = keyValue.value ?: return null
            return keyValue.takeIf { PsiTreeUtil.isAncestor(value, element, false) }
        }
    }
}

/** `tool.ruff.lint` for `[tool.ruff.lint]`, `lint.isort` for `lint.isort = …`. */
internal fun TomlKey.dottedName(): String = segments.joinToString(".") { it.name.orEmpty() }
