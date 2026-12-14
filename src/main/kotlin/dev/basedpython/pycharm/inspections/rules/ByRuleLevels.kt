package dev.basedpython.pycharm.inspections.rules

import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.project.Project
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import com.intellij.psi.PsiElement
import dev.basedpython.pycharm.lsp.ext.ByRule

/**
 * What the inspection profile says about the servers' rules, where it says something other than the
 * rule's own default: a rule switched off or on, or given a severity of its own.
 *
 * Only those. A rule whose inspection is left as it came keeps what the project's configuration gives
 * it — a `[tool.basedpython.rules]` that makes a `warn` rule an `error`, a `[tool.ruff.lint]` that
 * selects `B` — and is not undone by an inspection still at its default. So the profile's changes are
 * sent to the servers above the project's configuration: to `by` as its `configuration.rules`
 * ([overrides]), to `buff` as the editor's `lint.extendSelect` and `lint.ignore` ([buffSelection]),
 * which `buff` applies after the project's own selections; and a diagnostic of a changed rule is drawn
 * at the severity the profile gives it for its file, or not at all ([forDiagnostic]).
 */
internal object ByRuleLevels {

    /** What a diagnostic of a rule is drawn as. */
    sealed interface Drawn {
        /** As the server reported it. */
        data object AsReported : Drawn

        /** Not at all: the rule's inspection is switched off for the file. */
        data object Hidden : Drawn

        /** At the severity the profile gives the rule for the file. */
        data class At(val severity: HighlightSeverity, val key: HighlightDisplayKey) : Drawn
    }

    /** The rules a profile has `buff` select above the project's configuration, and those it has it ignore. */
    data class BuffSelection(val extendSelect: List<String>, val ignore: List<String>) {
        fun isEmpty(): Boolean = extendSelect.isEmpty() && ignore.isEmpty()
    }

    /** How a diagnostic [owner] reported under [code] in [file] is drawn, by [project]'s current profile. */
    fun forDiagnostic(project: Project, owner: RuleOwner, code: String, file: PsiElement): Drawn {
        val rule = ByRuleInspections.getInstance().rule(owner, code) ?: return Drawn.AsReported
        val key = HighlightDisplayKey.find(rule.shortName) ?: return Drawn.AsReported
        val profile = InspectionProjectProfileManager.getInstance(project).currentProfile
        if (!changed(profile, key, rule)) return Drawn.AsReported
        if (!profile.isToolEnabled(key, file)) return Drawn.Hidden
        return Drawn.At(profile.getErrorLevel(key, file).severity, key)
    }

    /** The `by` level of each of `by`'s [rules] [profile] changes from its default, `ignore` for one switched off. */
    fun overrides(profile: InspectionProfileImpl, rules: List<ByRule>): Map<String, String> = buildMap {
        for (rule in rules.map(InspectedRule::of)) {
            val key = HighlightDisplayKey.find(rule.shortName) ?: continue
            if (!changed(profile, key, rule)) continue
            put(rule.code, if (!profile.isToolEnabled(key)) ByRuleInspection.IGNORE else ByRuleInspection.levelFor(profile.getErrorLevel(key, null as PsiElement?).severity))
        }
    }

    /**
     * `buff`'s rules [profile] switches on that the default selection has not got, and those it
     * switches off that it has. A severity is no change here: `buff` has no levels, and the profile's
     * is how the rule's problems are drawn ([forDiagnostic]).
     */
    fun buffSelection(profile: InspectionProfileImpl, rules: List<InspectedRule>): BuffSelection {
        val select = mutableListOf<String>()
        val ignore = mutableListOf<String>()
        for (rule in rules) {
            if (rule.owner != RuleOwner.BUFF) continue
            val key = HighlightDisplayKey.find(rule.shortName) ?: continue
            val enabled = profile.isToolEnabled(key)
            if (enabled == rule.enabledByDefault) continue
            (if (enabled) select else ignore) += rule.code
        }
        return BuffSelection(select, ignore)
    }

    /** Whether [profile] has [rule]'s inspection other than as it comes: on where it is off, or at another severity. */
    private fun changed(profile: InspectionProfileImpl, key: HighlightDisplayKey, rule: InspectedRule): Boolean {
        if (profile.isToolEnabled(key) != rule.enabledByDefault) return true
        val tools = profile.getToolsOrNull(key.shortName, null) ?: return false
        if (tools.nonDefaultTools?.isNotEmpty() == true) return true
        return rule.enabledByDefault && profile.getErrorLevel(key, null as PsiElement?) != rule.defaultLevel
    }
}
