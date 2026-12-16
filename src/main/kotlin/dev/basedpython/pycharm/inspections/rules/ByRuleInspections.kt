package dev.basedpython.pycharm.inspections.rules

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.InspectionProfileEntry
import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.markdown.utils.convertMarkdownToHtml
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.text.StringUtil
import com.intellij.profile.codeInspection.InspectionProfileManager
import com.intellij.util.xmlb.annotations.XCollection
import dev.basedpython.pycharm.env.bundled.BundledBinaries
import dev.basedpython.pycharm.lsp.ext.BuffLinter
import dev.basedpython.pycharm.lsp.ext.BuffLinterCategory
import dev.basedpython.pycharm.lsp.ext.BuffRule
import dev.basedpython.pycharm.lsp.ext.ByRule
import dev.basedpython.pycharm.util.BasedPythonBundle

/** The server that reports a rule's diagnostics, and so owns the rule. */
internal enum class RuleOwner(private val shortNamePrefix: String) {
    /** The type checker: `invalid-assignment`. */
    BY("ByRule_"),

    /** The linter: `F401`. */
    BUFF("BuffRule_");

    /** The inspection's name for the rule a diagnostic reports as [code], and the key its settings and severity are kept under. */
    fun shortName(code: String): String = shortNamePrefix + code
}

/**
 * A rule as its inspection shows it, whichever server owns it: [code] is what a diagnostic reported
 * under it carries as its `code`.
 */
internal data class InspectedRule(
    val owner: RuleOwner,
    val code: String,
    val displayName: String,
    /** Under *basedpython*: the server's rules, and for `buff`'s the linter. */
    val groupPath: List<String>,
    val summary: String?,
    /** In markdown; null from a server that sends none. */
    val documentation: String?,
    val enabledByDefault: Boolean,
    val defaultLevel: HighlightDisplayLevel,
) {
    val shortName: String get() = owner.shortName(code)

    /** Its inspection's description ([ByRuleInspection.getStaticDescription]), made once, as the page asks for it on every selection. */
    val description: String by lazy {
        buildString {
            append("<html><body>")
            if (!documentation.isNullOrBlank()) append(convertMarkdownToHtml(documentation))
            else append("<p>").append(StringUtil.escapeXmlEntities(StringUtil.capitalize(summary.orEmpty()))).append("</p>")
            val note = when (owner) {
                RuleOwner.BY -> "rules.inspection.description"
                RuleOwner.BUFF -> "rules.inspection.buffDescription"
            }
            append("<p>").append(BasedPythonBundle.message(note, code)).append("</p>")
            append("</body></html>")
        }
    }

    companion object {
        fun of(rule: ByRule) = InspectedRule(
            owner = RuleOwner.BY,
            code = rule.name,
            displayName = ByRuleInspection.withStatus(rule.name, rule.status),
            groupPath = listOf(BasedPythonBundle.message("rules.inspection.root"), BasedPythonBundle.message("rules.inspection.group")),
            summary = rule.summary,
            documentation = rule.documentation,
            enabledByDefault = rule.defaultLevel != ByRuleInspection.IGNORE,
            defaultLevel = ByRuleInspection.levelOf(rule.defaultLevel) ?: HighlightDisplayLevel.WARNING,
        )

        /**
         * A rule of `buff`'s, named as its documentation titles it, `unused-import (F401)`, under its
         * linter's name. Every one at a warning, as `buff` reports a rule: it has no levels, only rules
         * selected or not.
         */
        fun of(rule: BuffRule, linters: Map<String, String>) = InspectedRule(
            owner = RuleOwner.BUFF,
            code = rule.code,
            displayName = ByRuleInspection.withStatus("${rule.name} (${rule.code})", rule.status),
            groupPath = listOf(
                BasedPythonBundle.message("rules.inspection.root"),
                BasedPythonBundle.message("rules.inspection.buffGroup"),
                linters[rule.linter] ?: rule.linter ?: BasedPythonBundle.message("rules.inspection.buffGroup"),
            ),
            summary = rule.summary,
            documentation = rule.documentation,
            enabledByDefault = rule.defaultSelected,
            defaultLevel = HighlightDisplayLevel.WARNING,
        )
    }
}

/**
 * One inspection per rule `by` and `buff` check, `invalid-assignment`, `unused-import (F401)`, …,
 * under *Settings | Editor | Inspections | basedpython*: `by`'s under *by rules*, `buff`'s under
 * *buff rules* by linter. Each is described by the rule's documentation, at the rule's default level,
 * switched off where the rule is `ignore`d, or for `buff` not selected, by default. What the rules are
 * is `by/rules`' and `buff/rules`' answer ([ByRuleRefresh]), kept here between sessions so that the
 * inspections exist, and a profile's settings for them are read, before either server has started.
 *
 * The rules are the servers' and change with them, so there is no inspection class per rule to
 * register; each is a [ByRuleInspection], described by a [ByRuleInspectionEP], added to the profiles
 * as the servers name them. They find nothing themselves: a rule's diagnostics are the server's,
 * drawn by the language server client, and each is matched to its rule's inspection by its `code`
 * ([ByRuleLevels]), which is what makes a severity changed here, or a rule switched off, apply.
 *
 * Removed with the plugin: the tools come out of every profile and their keys are unregistered, so
 * nothing of the plugin's stays in the platform's registries.
 */
@Service(Service.Level.APP)
@State(name = "BasedPythonByRules", storages = [Storage(StoragePathMacros.CACHE_FILE)])
internal class ByRuleInspections : PersistentStateComponent<ByRuleInspections.State>, Disposable {

    class State {
        @XCollection(style = XCollection.Style.v2)
        var rules: MutableList<StoredRule> = mutableListOf()

        @XCollection(style = XCollection.Style.v2)
        var buffRules: MutableList<StoredBuffRule> = mutableListOf()

        @XCollection(style = XCollection.Style.v2)
        var buffLinters: MutableList<StoredLinter> = mutableListOf()
    }

    /** A rule of `by`'s as kept between sessions. */
    class StoredRule {
        var name: String = ""
        var summary: String? = null
        var defaultLevel: String? = null
        var status: String? = null
        var documentation: String? = null

        fun rule() = ByRule(name, summary, defaultLevel, status, documentation)

        companion object {
            fun of(rule: ByRule) = StoredRule().apply {
                name = rule.name; summary = rule.summary; defaultLevel = rule.defaultLevel; status = rule.status; documentation = rule.documentation
            }
        }
    }

    /** A rule of `buff`'s as kept between sessions. */
    class StoredBuffRule {
        var code: String = ""
        var name: String = ""
        var linter: String? = null
        var summary: String? = null
        var fix: String? = null
        var status: String? = null
        var defaultSelected: Boolean = false
        var documentation: String? = null

        fun rule() = BuffRule(code, name, linter, summary, fix, status, defaultSelected, documentation)

        companion object {
            fun of(rule: BuffRule) = StoredBuffRule().apply {
                code = rule.code; name = rule.name; linter = rule.linter; summary = rule.summary; fix = rule.fix
                status = rule.status; defaultSelected = rule.defaultSelected; documentation = rule.documentation
            }
        }
    }

    /** A linter of `buff`'s as kept between sessions: what a rule's group is named from, and the prefixes a selector may name. */
    class StoredLinter {
        var prefix: String = ""
        var name: String = ""
        var url: String? = null

        @XCollection(style = XCollection.Style.v2)
        var categories: MutableList<StoredCategory> = mutableListOf()

        fun linter() = BuffLinter(prefix, name, url, categories.map { BuffLinterCategory(it.prefix, it.name) }.ifEmpty { null })

        companion object {
            fun of(linter: BuffLinter) = StoredLinter().apply {
                prefix = linter.prefix; name = linter.name; url = linter.url
                categories = linter.categories.orEmpty().map { StoredCategory().apply { prefix = it.prefix; name = it.name } }.toMutableList()
            }
        }
    }

    class StoredCategory {
        var prefix: String = ""
        var name: String = ""
    }

    @Volatile
    private var state = State()

    /** [state]'s rules as their inspections show them, made once per state. */
    @Volatile
    private var inspected: Inspected? = null

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    /** `by`'s rules as `by` last named them. */
    val rules: List<ByRule> get() = state.rules.map { it.rule() }

    /** `buff`'s rules as `buff` last named them. */
    val buffRules: List<BuffRule> get() = state.buffRules.map { it.rule() }

    /** `buff`'s linters as `buff` last named them. */
    val buffLinters: List<BuffLinter> get() = state.buffLinters.map { it.linter() }

    /** Every rule of both servers, as its inspection shows it. */
    fun inspected(): List<InspectedRule> {
        val current = state
        return index(current).rules
    }

    /** [code]'s rule of [owner]'s, or null when [owner] has named no such rule. */
    fun rule(owner: RuleOwner, code: String): InspectedRule? = index(state).byShortName[owner.shortName(code)]

    private fun index(current: State): Inspected {
        inspected?.let { if (it.of === current) return it }
        val linters = current.buffLinters.associate { it.prefix to it.name }
        val rules = current.rules.map { InspectedRule.of(it.rule()) } + current.buffRules.map { InspectedRule.of(it.rule(), linters) }
        return Inspected(current, rules, rules.associateBy { it.shortName }).also { inspected = it }
    }

    /** The rules of the state [of], once built: a diagnostic looks its rule up by short name, of some 1,300. */
    private class Inspected(val of: State, val rules: List<InspectedRule>, val byShortName: Map<String, InspectedRule>)

    /**
     * Whether [code], a diagnostic's from [owner], may name one of [owner]'s rules: it is one of its
     * rules, or [owner] has not named its rules yet, so nothing says it is not.
     */
    fun mayBeRule(owner: RuleOwner, code: String): Boolean {
        val named = when (owner) {
            RuleOwner.BY -> state.rules.isNotEmpty()
            RuleOwner.BUFF -> state.buffRules.isNotEmpty()
        }
        return !named || rule(owner, code) != null
    }

    /**
     * Keeps [rules] as `by`'s rules from now on, and adds an inspection to every profile for each one
     * it has not got yet. Whether anything changed.
     *
     * The rules are the application's, and each project's `by` answers in turn, so a `by` from before
     * `by/rules` gave documentation, in a venv of one project, answered after a newer one in another
     * and the rules' pages lost their documentation (measured: a `by` of 2026-11-17 beside 0.0.9). A
     * rule is kept with the documentation it was last given, where the answer has none for it.
     */
    fun update(rules: List<ByRule>): Boolean {
        val known = this.rules.associateBy { it.name }
        val rules = rules.map { if (it.documentation != null) it else it.copy(documentation = known[it.name]?.documentation) }
        if (rules == this.rules) return false
        state = copy(state).apply { this.rules = rules.map(StoredRule::of).toMutableList() }
        installEverywhere()
        return true
    }

    /** As [update], for `buff`'s rules and the linters they are grouped by. */
    fun updateBuff(rules: List<BuffRule>, linters: List<BuffLinter>): Boolean {
        // A preview rule that has only a name, as `pytest-fixture-autouse`, is never reported under a code, so no
        // diagnostic could reach its inspection, and every such rule would share one short name.
        val known = buffRules.associateBy { it.code }
        // as by's (update): a rule's documentation stays where the answer has none for it
        val coded = rules.filter { it.code.isNotEmpty() }
            .map { if (it.documentation != null) it else it.copy(documentation = known[it.code]?.documentation) }
        if (coded == buffRules && linters == buffLinters) return false
        val stored = linters.map(StoredLinter::of)
        state = copy(state).apply {
            buffRules = coded.map(StoredBuffRule::of).toMutableList()
            buffLinters = stored.toMutableList()
        }
        installEverywhere()
        return true
    }

    private fun copy(state: State) = State().also {
        it.rules = state.rules
        it.buffRules = state.buffRules
        it.buffLinters = state.buffLinters
    }

    /** Adds the rules' inspections to the application's profiles and to every open project's. */
    fun installEverywhere() {
        install(InspectionProfileManager.getInstance(), null)
        for (project in ProjectManager.getInstance().openProjects) install(InspectionProfileManager.getInstance(project), project)
    }

    /**
     * Adds the rules' inspections that [manager]'s profiles do not have yet. A profile is initialized
     * first, so that the settings it has stored for them are what they are read from.
     *
     * The platform's base profile ([InspectionProfileImpl.BASE_PROFILE]) gets them first, though it is
     * in no manager's profiles: a profile writes out each tool that differs from the base profile's, and
     * a tool the base profile has not got differs, so every profile wrote every rule at its default level
     * into its file (measured). It is also what a profile takes a tool's level and whether it is on from.
     */
    fun install(manager: InspectionProfileManager, project: Project?) {
        val rules = inspected()
        if (rules.isEmpty()) return
        installInto(InspectionProfileImpl.BASE_PROFILE.get(), rules, null)
        for (profile in manager.profiles) installInto(profile, rules, project)
    }

    private fun installInto(profile: InspectionProfileImpl, rules: List<InspectedRule>, project: Project?) {
        profile.initInspectionTools(project)
        var added = false
        for (rule in rules) {
            if (profile.getToolsOrNull(rule.shortName, project) != null) continue
            profile.addTool(project, LocalInspectionToolWrapper(ByRuleInspectionEP(rule, plugin)), null)
            added = true
        }
        if (added) profile.profileChanged()
    }

    /**
     * This plugin, which the rules' inspections belong to: the descriptor of the inspections it
     * registers in `plugin.xml`. Asked of them because every lookup of a plugin's own descriptor —
     * `PluginManagerCore.getPlugin`, `PluginManager.getPluginByClass` — is internal API.
     */
    private val plugin: PluginDescriptor by lazy {
        LocalInspectionEP.LOCAL_INSPECTION.extensionList.first { it.pluginDescriptor.pluginId.idString == BundledBinaries.PLUGIN_ID }.pluginDescriptor
    }

    /** Takes every rule's inspection out of the base profile, the profiles of the application and of every open project, and out of the key registry. */
    override fun dispose() {
        val shortNames = inspected().map { it.shortName }
        val base = InspectionProfileImpl.BASE_PROFILE.get()
        for (shortName in shortNames) base.getToolsOrNull(shortName, null)?.tool?.let(base::removeTool)
        val managers = listOf(InspectionProfileManager.getInstance() to null) +
            ProjectManager.getInstance().openProjects.map { InspectionProfileManager.getInstance(it) to it }
        for ((manager, project) in managers) for (profile in manager.profiles) {
            for (shortName in shortNames) profile.getToolsOrNull(shortName, project)?.tool?.let(profile::removeTool)
        }
        for (shortName in shortNames) HighlightDisplayKey.unregister(shortName)
    }

    companion object {
        fun getInstance(): ByRuleInspections = ApplicationManager.getApplication().service()
    }
}

/**
 * A rule's inspection as the platform describes an inspection — its name, group, default level and
 * description — so that a profile's wrapper of it is made from this, as one of a registered
 * `<localInspection>` is, though nothing registers it.
 *
 * That is what lets the plugin unload. A wrapper made from the tool alone
 * (`LocalInspectionToolWrapper(tool)`) asks `InspectionToolRegistrar.findInspectionEP` for the tool's
 * extension, finds none, and caches the tool's class against that answer in the registrar's
 * `inconsistentInspectionNameCache`, which only an inspection being registered or a registered one
 * being removed clears: after the plugin was disabled, [ByRuleInspection]'s class was still there, and
 * the plugin's class loader with it (measured in PyCharm 263.7528). A wrapper made from an extension
 * never asks.
 *
 * Its copies, which every settings page and every scope makes, are the same rule's too: the platform
 * copies a wrapper made from an extension with [instantiateTool], where it copies one made from a tool
 * by the tool's no-argument constructor, which a rule's inspection has not got.
 */
internal class ByRuleInspectionEP(private val rule: InspectedRule, plugin: PluginDescriptor) : LocalInspectionEP() {
    init {
        implementationClass = ByRuleInspection::class.java.name
        shortName = rule.shortName
        displayName = rule.displayName
        groupDisplayName = rule.groupPath.last()
        groupPath = rule.groupPath.dropLast(1).joinToString(",")
        enabledByDefault = rule.enabledByDefault
        level = rule.defaultLevel.name
        hasStaticDescription = true
        setPluginDescriptor(plugin)
    }

    override fun instantiateTool(): InspectionProfileEntry = ByRuleInspection(rule)
}

/**
 * A rule of `by`'s or `buff`'s as an inspection: named and described by the rule, at the rule's
 * default level. It inspects nothing itself — see [ByRuleInspections].
 */
internal class ByRuleInspection(private val rule: InspectedRule) : LocalInspectionTool() {

    override fun getShortName(): String = rule.shortName

    override fun getDisplayName(): String = rule.displayName

    override fun getGroupDisplayName(): String = rule.groupPath.last()

    override fun getGroupPath(): Array<String> = rule.groupPath.toTypedArray()

    /**
     * The rule's documentation, as `by explain rule` and `buff rule` print it, and what switching the
     * rule off or on here does. Made without a lock, by the markdown converter that takes none, since
     * the settings ask for it as they lay out a page; so the documentation's examples are not
     * highlighted, as no inspection's description is.
     */
    override fun getStaticDescription(): String = rule.description

    override fun getDefaultLevel(): HighlightDisplayLevel = rule.defaultLevel

    override fun isEnabledByDefault(): Boolean = rule.enabledByDefault

    companion object {
        private const val PREVIEW = "preview"
        private const val DEPRECATED = "deprecated"
        const val IGNORE = "ignore"

        /** [name] and whether the rule is a preview or deprecated. */
        fun withStatus(name: String, status: String?): String = when (status) {
            PREVIEW -> BasedPythonBundle.message("rules.inspection.preview", name)
            DEPRECATED -> BasedPythonBundle.message("rules.inspection.deprecated", name)
            else -> name
        }

        /** A `by` level as a severity; null for `ignore`, which is no severity but switched off. */
        fun levelOf(level: String?): HighlightDisplayLevel? = when (level) {
            "error" -> HighlightDisplayLevel.ERROR
            "warn" -> HighlightDisplayLevel.WARNING
            else -> null
        }

        /** A severity as the `by` level nearest it: `error` from an error up, `warn` below. */
        fun levelFor(severity: HighlightSeverity): String = if (severity >= HighlightSeverity.ERROR) "error" else "warn"
    }
}
