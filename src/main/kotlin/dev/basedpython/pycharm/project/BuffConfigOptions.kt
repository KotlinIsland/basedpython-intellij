package dev.basedpython.pycharm.project

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.XCollection
import dev.basedpython.pycharm.lsp.ext.BuffConfigOption
import dev.basedpython.pycharm.lsp.ext.BuffDeprecation

/**
 * `buff`'s configuration as `buff/configOptions` last described it: every option of `[tool.ruff]`
 * (or of a `ruff.toml`) and every section, with its documentation, type, default and an example. What
 * `pyproject.toml`'s completion ([PyprojectCompletionContributor]) and Quick Documentation
 * ([PyprojectDocumentationTargetProvider]) offer, so they offer what the `buff` beside `by` reads rather than
 * a list copied from a schema, which went out of date as the fork added options. Kept between sessions,
 * so a file opened before `buff` has started is completed as the last one said.
 */
@Service(Service.Level.APP)
@State(name = "BasedPythonBuffConfigOptions", storages = [Storage(StoragePathMacros.CACHE_FILE)])
internal class BuffConfigOptions : PersistentStateComponent<BuffConfigOptions.State> {

    class State {
        @XCollection(style = XCollection.Style.v2)
        var options: MutableList<StoredOption> = mutableListOf()
    }

    class StoredOption {
        var name: String = ""
        var kind: String = ""
        var doc: String? = null
        var default: String? = null
        var valueType: String? = null
        var example: String? = null
        var scope: String? = null
        var deprecatedSince: String? = null
        var deprecatedMessage: String? = null
        var deprecated: Boolean = false

        fun option() = BuffConfigOption(
            name, kind, doc, default, valueType, example, scope,
            if (deprecated) BuffDeprecation(deprecatedSince, deprecatedMessage) else null,
        )

        companion object {
            fun of(option: BuffConfigOption) = StoredOption().apply {
                name = option.name; kind = option.kind; doc = option.doc; default = option.default
                valueType = option.valueType; example = option.example; scope = option.scope
                deprecated = option.deprecated != null
                deprecatedSince = option.deprecated?.since; deprecatedMessage = option.deprecated?.message
            }
        }
    }

    @Volatile
    private var state = State()

    /** [state]'s options by name, made once per state. */
    @Volatile
    private var byName: Pair<State, Map<String, BuffConfigOption>>? = null

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    /** Every option and section, by its dotted name from the top of `[tool.ruff]`: `lint.select`. */
    fun options(): Map<String, BuffConfigOption> {
        val current = state
        byName?.let { (of, options) -> if (of === current) return options }
        val options = current.options.map { it.option() }.associateBy { it.name }
        byName = current to options
        return options
    }

    /** Keeps [options] as `buff`'s from now on. */
    fun update(options: List<BuffConfigOption>) {
        if (options == this.options().values.toList()) return
        state = State().apply { this.options = options.map(StoredOption::of).toMutableList() }
    }

    companion object {
        const val FIELD = "field"
        const val SECTION = "section"

        fun getInstance(): BuffConfigOptions = ApplicationManager.getApplication().service()
    }
}

/** Whether [this] option takes rule selectors, `F401`, `E`, `ALL`: `lint.select`, or each value of `lint.per-file-ignores`. */
internal val BuffConfigOption.takesRuleSelectors: Boolean get() = valueType?.contains("RuleSelector") == true

/**
 * The values [this] option takes when its type is a choice of strings, `"double" | "single"`, or a
 * boolean; empty for any other type, which there is no list of.
 */
internal val BuffConfigOption.choices: List<String>
    get() {
        val type = valueType?.trim() ?: return emptyList()
        if (type == "bool") return listOf("true", "false")
        val parts = type.split('|').map { it.trim() }
        if (parts.isEmpty() || parts.any { !CHOICE.matches(it) }) return emptyList()
        return parts.map { it.removeSurrounding("\"") }
    }

private val CHOICE = Regex("\"[^\"]+\"")
