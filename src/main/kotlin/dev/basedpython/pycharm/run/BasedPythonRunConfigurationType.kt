package dev.basedpython.pycharm.run

import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.openapi.project.Project
import dev.basedpython.pycharm.BasedPythonIcons
import dev.basedpython.pycharm.util.BasedPythonBundle
import javax.swing.Icon

class BasedPythonRunConfigurationType : ConfigurationType {
    override fun getDisplayName(): String = "basedpython"
    override fun getConfigurationTypeDescription(): String = BasedPythonBundle.message("runConfiguration.type.description")
    override fun getIcon(): Icon = BasedPythonIcons.Logo
    override fun getId(): String = ID

    val runFactory: ConfigurationFactory = RunFactory(this)
    val buildFactory: ConfigurationFactory = BuildFactory(this)
    val checkFactory: ConfigurationFactory = CheckFactory(this)
    val compileFactory: ConfigurationFactory = CompileFactory(this)

    override fun getConfigurationFactories(): Array<ConfigurationFactory> =
        arrayOf(runFactory, buildFactory, checkFactory, compileFactory)

    companion object {
        const val ID = "BasedPythonRunConfiguration"
        @JvmStatic
        fun getInstance(): BasedPythonRunConfigurationType =
            com.intellij.execution.configurations.ConfigurationTypeUtil.findConfigurationType(BasedPythonRunConfigurationType::class.java)
    }

    class RunFactory(type: BasedPythonRunConfigurationType) : ConfigurationFactory(type) {
        override fun getId(): String = "Run"
        override fun getName(): String = BasedPythonBundle.message("runConfiguration.factory.run")
        override fun createTemplateConfiguration(project: Project): RunConfiguration =
            ByRunConfiguration(project, this, "by run")
        override fun getOptionsClass(): Class<out com.intellij.execution.configurations.RunConfigurationOptions> =
            ByRunOptions::class.java
    }

    class BuildFactory(type: BasedPythonRunConfigurationType) : ConfigurationFactory(type) {
        override fun getId(): String = "Build"
        override fun getName(): String = BasedPythonBundle.message("runConfiguration.factory.build")
        override fun createTemplateConfiguration(project: Project): RunConfiguration =
            ByBuildConfiguration(project, this, "by build")
        override fun getOptionsClass(): Class<out com.intellij.execution.configurations.RunConfigurationOptions> =
            ByBuildOptions::class.java
    }

    class CheckFactory(type: BasedPythonRunConfigurationType) : ConfigurationFactory(type) {
        override fun getId(): String = "Check"
        override fun getName(): String = BasedPythonBundle.message("runConfiguration.factory.check")
        override fun createTemplateConfiguration(project: Project): RunConfiguration =
            ByCheckConfiguration(project, this, "by check")
        override fun getOptionsClass(): Class<out com.intellij.execution.configurations.RunConfigurationOptions> =
            ByCheckOptions::class.java
    }

    class CompileFactory(type: BasedPythonRunConfigurationType) : ConfigurationFactory(type) {
        override fun getId(): String = "Compile"
        override fun getName(): String = BasedPythonBundle.message("runConfiguration.factory.compile")
        override fun createTemplateConfiguration(project: Project): RunConfiguration =
            ByCompileConfiguration(project, this, "by compile")
        override fun getOptionsClass(): Class<out com.intellij.execution.configurations.RunConfigurationOptions> =
            ByCompileOptions::class.java
    }
}
