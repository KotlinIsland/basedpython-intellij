package dev.basedpython.pycharm.tasks

import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement

/**
 * A run of the task declared on the line the context is at: the gutter icon's, and the editor's
 * *Run* on that line.
 *
 * Fills the configuration as the task tool window does ([ByTaskActions.fill]), so a task run from
 * either is one configuration, which [isConfigurationFromContext] finds again by the key the tool
 * window stores verdicts under.
 *
 * Dumb aware, as it reads the document's text and no index.
 */
internal class ByTaskRunConfigurationProducer : LazyRunConfigurationProducer<ByTaskConfiguration>(), DumbAware {

    override fun getConfigurationFactory(): ConfigurationFactory = ByTaskConfigurationType.getInstance().taskFactory

    override fun setupConfigurationFromContext(
        configuration: ByTaskConfiguration,
        context: ConfigurationContext,
        sourceElement: Ref<PsiElement>,
    ): Boolean {
        val element = context.psiLocation ?: return false
        val node = ByTaskGutter.getInstance(context.project).taskAt(element, atLineStart = false) ?: return false
        ByTaskActions.fill(context.project, node, configuration)
        return true
    }

    override fun isConfigurationFromContext(configuration: ByTaskConfiguration, context: ConfigurationContext): Boolean {
        val element = context.psiLocation ?: return false
        val node = ByTaskGutter.getInstance(context.project).taskAt(element, atLineStart = false) ?: return false
        return configuration.taskKey() == node.key
    }
}
