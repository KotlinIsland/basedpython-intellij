package dev.basedpython.pycharm.lsp.diagnostics

import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.PsiDocumentManager
import dev.basedpython.pycharm.inspections.rules.RuleOwner
import dev.basedpython.pycharm.inspections.rules.ByRuleInspections
import dev.basedpython.pycharm.inspections.rules.ByRuleLevels

import com.intellij.codeInsight.intention.EmptyIntentionAction
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.annotation.AnnotationBuilder
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.openapi.util.TextRange
import com.intellij.platform.lsp.api.customization.LspDiagnosticsSupport
import dev.basedpython.pycharm.inspections.explain.ExplainRuleFix
import dev.basedpython.pycharm.markup.ByCodeSpans
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DiagnosticTag
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.colors.TextAttributesKey

/**
 * Renders a server diagnostic's tooltip as the HTML a tooltip actually is.
 *
 * The platform passes the message straight through to `AnnotationBuilder.tooltip`, which takes
 * HTML — so a message from `by` arrives with its markdown backticks intact and its `<`s read as
 * tags. ``Object of type `<class 'int'>` is not callable`` reached the user as *Object of type ``
 * `` is not callable*: backticks shown, the type itself eaten by Swing's HTML parser.
 *
 * [ByCodeSpans] escapes it and gives the code spans a `<code>` each. Only the tooltip: the
 * *message* stays exactly as the server wrote it, because that is the plain-text side of the
 * diagnostic — the Problems view, the error stripe, "Copy problem description" — where backticks
 * are how a type is quoted and HTML would be the wrong thing entirely.
 *
 * The text comes from [getMessage], never from `diagnostic.message` directly. LSP 3.18 lets a
 * diagnostic message be a `MarkupContent`, and lsp4j followed: `Diagnostic.getMessage()` returns
 * `Either<String, MarkupContent>`. [LspDiagnosticsSupport.getMessage] is where the platform turns
 * either into the `String` a tooltip is built from.
 */
internal class ByDiagnosticsSupport(private val owner: RuleOwner) : LspDiagnosticsSupport() {
    override fun getTooltip(diagnostic: Diagnostic): String = ByCodeSpans.toHtml(getMessage(diagnostic))

    /**
     * Every diagnostic that names its rule offers to explain it; see [ExplainRuleFix]. A code that is
     * no rule of its server's ([owner]), as `stale-api-lock` on an `api.lock`, has nothing to explain
     * and is drawn as the platform draws it. Each server's diagnostics are matched to that server's
     * rules: with `by`'s alone, every one of `buff`'s, `F401` among them, was no rule, and offered no
     * explanation. And it is drawn
     * as its rule's inspection says ([ByRuleLevels]): not at all where the profile switches the rule
     * off for the file, at the profile's severity where it gives one, and as `by` reported it where
     * the profile leaves the rule as it comes. Alt+Enter offers the inspection's settings and switching
     * it off as the platform offers an inspection's ([withRuleFixes]).
     */
    override fun createAnnotation(
        holder: AnnotationHolder,
        diagnostic: Diagnostic,
        textRange: TextRange,
        quickFixes: List<IntentionAction>,
    ) {
        if (ExplainRuleFix.codeOf(diagnostic) == UNREACHABLE_CODE) return unreachable(holder, diagnostic, textRange, quickFixes)
        val code = ExplainRuleFix.codeOf(diagnostic)?.takeIf { ByRuleInspections.getInstance().mayBeRule(owner, it) }
            ?: return plain(holder, diagnostic, textRange, quickFixes)
        val file = holder.currentAnnotationSession.file
        val drawn = ByRuleLevels.forDiagnostic(file.project, owner, code, file)
        if (drawn == ByRuleLevels.Drawn.Hidden) return
        val severity = (drawn as? ByRuleLevels.Drawn.At)?.severity ?: getHighlightSeverity(diagnostic) ?: return
        val key = (drawn as? ByRuleLevels.Drawn.At)?.key ?: HighlightDisplayKey.find(owner.shortName(code))
        var builder = holder.newAnnotation(severity, getMessage(diagnostic)).tooltip(getTooltip(diagnostic)).range(textRange)
        if (textRange.isEmpty) {
            val document = PsiDocumentManager.getInstance(file.project).getDocument(file)
            if (document != null && textRange.startOffset == document.getLineEndOffset(document.getLineNumber(textRange.startOffset))) {
                builder = builder.afterEndOfLine()
            }
        }
        getSpecialHighlightType(diagnostic)?.let { builder = builder.highlightType(it) }
        // drawn as by reported it: as its kind of diagnostic is; at a severity of the profile's, as that severity is
        if (drawn !is ByRuleLevels.Drawn.At) attributesKey(diagnostic)?.let { builder = builder.textAttributes(it) }
        builder = withRuleFixes(builder, quickFixes, key)
        builder.newFix(ExplainRuleFix(code)).registerFix().create()
    }

    /**
     * The server's fixes for a diagnostic of a rule, with the rule's inspection options under each, as
     * the platform puts an inspection's under each of its fixes; and with no fix from the server, an
     * *Inspection 'rule' options* entry of its own, as the platform adds one for a problem without a
     * fix (`LocalInspectionsPass.getQuickFixes`).
     *
     * Not under *Explain rule*: the platform adds a *Fix all 'rule' problems in file* to the options of
     * every fix that has them, which for Explain would explain the rule once for each of its problems.
     * With them only under Explain, as they were, Alt+Enter showed no way to the rule's inspection, and
     * the options sat behind the arrow of the one entry that is no fix (measured).
     */
    private fun withRuleFixes(builder: AnnotationBuilder, quickFixes: List<IntentionAction>, key: HighlightDisplayKey?): AnnotationBuilder {
        if (key == null) return quickFixes.fold(builder) { b, fix -> b.withFix(fix) }
        if (quickFixes.isEmpty()) {
            val name = HighlightDisplayKey.getDisplayNameByKey(key) ?: return builder
            return builder.newFix(EmptyIntentionAction(name)).key(key).registerFix()
        }
        return quickFixes.fold(builder) { b, fix -> b.newFix(fix).key(key).registerFix() }
    }

    /**
     * A diagnostic that is no rule of `by`'s, drawn as the platform draws one, except that an
     * Information or Hint is drawn as [attributesKey] says.
     */
    private fun plain(holder: AnnotationHolder, diagnostic: Diagnostic, textRange: TextRange, quickFixes: List<IntentionAction>) {
        val severity = getHighlightSeverity(diagnostic) ?: return
        var builder = holder.newAnnotation(severity, getMessage(diagnostic)).tooltip(getTooltip(diagnostic)).range(textRange)
        if (textRange.isEmpty) {
            val file = holder.currentAnnotationSession.file
            val document = PsiDocumentManager.getInstance(file.project).getDocument(file)
            if (document != null && textRange.startOffset == document.getLineEndOffset(document.getLineNumber(textRange.startOffset))) {
                builder = builder.afterEndOfLine()
            }
        }
        getSpecialHighlightType(diagnostic)?.let { builder = builder.highlightType(it) }
        attributesKey(diagnostic)?.let { builder = builder.textAttributes(it) }
        for (fix in quickFixes) builder = builder.withFix(fix)
        builder.create()
    }

    /**
     * Information and an untagged Hint as PyCharm's ty integration has them: an Information at the
     * platform's weak-warning severity, a Hint at `INFORMATION`, which neither the Problems view nor
     * the inspection widget counts. A Hint tagged `Unnecessary` or `Deprecated` keeps the platform's
     * weak warning, whose layer its grey or strikethrough needs to be drawn over the code's colours.
     */
    override fun getHighlightSeverity(diagnostic: Diagnostic): HighlightSeverity? =
        if (diagnostic.severity == DiagnosticSeverity.Hint && !isTagged(diagnostic)) HighlightSeverity.INFORMATION
        else super.getHighlightSeverity(diagnostic)

    /** The look of an untagged Information or Hint ([ByDiagnosticColors]); null for every other diagnostic. */
    private fun attributesKey(diagnostic: Diagnostic): TextAttributesKey? = when {
        isTagged(diagnostic) -> null
        diagnostic.severity == DiagnosticSeverity.Information -> ByDiagnosticColors.INFORMATION
        diagnostic.severity == DiagnosticSeverity.Hint -> ByDiagnosticColors.HINT
        else -> null
    }

    private fun isTagged(diagnostic: Diagnostic): Boolean =
        diagnostic.tags.orEmpty().any { it == DiagnosticTag.Unnecessary || it == DiagnosticTag.Deprecated }

    /**
     * Code `by` says is unreachable, from a `by` that colours it itself: each of its tokens carries
     * the `unreachable` modifier, mapped to its kind's faded colour ([dev.basedpython.pycharm.editor.colors.ByUnreachableColors]).
     * So the hint draws no colour of its own, where an unused symbol's grey would be drawn over those
     * colours; it keeps its severity, its row in the Problems view and its fixes. `by` gives these
     * hints the code [UNREACHABLE_CODE] only for a client that asks for the modifier; any other
     * `Unnecessary` hint is still drawn grey.
     */
    private fun unreachable(holder: AnnotationHolder, diagnostic: Diagnostic, textRange: TextRange, quickFixes: List<IntentionAction>) {
        val severity = getHighlightSeverity(diagnostic) ?: return
        var builder = holder.newAnnotation(severity, getMessage(diagnostic))
            .tooltip(getTooltip(diagnostic))
            .range(textRange)
            .enforcedTextAttributes(TextAttributes())
        for (fix in quickFixes) builder = builder.withFix(fix)
        builder.create()
    }

    companion object {
        /** The code `by` gives a hint over unreachable code whose tokens it marks `unreachable`. */
        const val UNREACHABLE_CODE: String = "unreachable-code"
    }
}
