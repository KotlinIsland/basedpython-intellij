package dev.basedpython.pycharm.inspections.rules

import com.intellij.codeInspection.InspectionProfile
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.profile.ProfileChangeAdapter
import com.intellij.profile.codeInspection.InspectionProfileManager
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import dev.basedpython.pycharm.lang.dialect.BasedPythonProjectDetector
import dev.basedpython.pycharm.lsp.ByLspLifecycleListener
import dev.basedpython.pycharm.lsp.askBy
import dev.basedpython.pycharm.lsp.ext.BuffServerExtensions
import dev.basedpython.pycharm.lsp.ext.ByServerExtensions
import dev.basedpython.pycharm.lsp.reload.BasedPythonLspReloader
import dev.basedpython.pycharm.project.BuffConfigOptions
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.LspServerState
import dev.basedpython.pycharm.lsp.BuffLspServerSupportProvider
import dev.basedpython.pycharm.lsp.ByLspServerSupportProvider

/**
 * Asks a `by` or `buff` that has just started what its rules are, and makes them the inspections
 * ([ByRuleInspections]). A server without the request leaves the inspections as the last one said.
 */
internal class ByRuleRefresh(private val project: Project) : ByLspLifecycleListener {

    /**
     * Asks on a thread of its own: this is called before the client has told the server it is
     * `initialized`, and a server answers nothing before that, so asking here waited out its timeout.
     */
    override fun serverInitialized(serverName: String) {
        if (project.isDisposed) return
        val refresh: () -> Boolean = when (serverName) {
            "by" -> ::refreshBy
            "buff" -> ::refreshBuff
            else -> return
        }
        ApplicationManager.getApplication().executeOnPooledThread {
            if (project.isDisposed || !refresh()) return@executeOnPooledThread
            // a rule the server did not have before may be one the profile changes
            ByRuleConfiguration.getInstance(project).pushIfChanged()
        }
    }

    private fun refreshBy(): Boolean {
        val server = running(ByLspServerSupportProvider::class.java) ?: return false
        val rules = server.askBy("by/rules", TIMEOUT_MS) { (it as ByServerExtensions).rules() }.value ?: return false
        return ByRuleInspections.getInstance().update(rules)
    }

    /**
     * The rules and the linters both, or neither: a rule is grouped by its linter's name. The
     * configuration's options ([BuffConfigOptions]) apart, since nothing of the rules' depends on them.
     */
    private fun refreshBuff(): Boolean {
        val server = running(BuffLspServerSupportProvider::class.java) ?: return false
        server.askBy("buff/configOptions", TIMEOUT_MS) { (it as BuffServerExtensions).configOptions() }.value
            ?.let(BuffConfigOptions.getInstance()::update)
        val rules = server.askBy("buff/rules", TIMEOUT_MS) { (it as BuffServerExtensions).rules() }.value ?: return false
        val linters = server.askBy("buff/linters", TIMEOUT_MS) { (it as BuffServerExtensions).linters() }.value ?: return false
        return ByRuleInspections.getInstance().updateBuff(rules, linters)
    }

    private fun running(provider: Class<out LspIntegrationProvider>) =
        LspClientManager.getInstance(project).getClients(provider).firstOrNull { it.state == LspServerState.Running }

    private companion object {
        /** A server still loading its project answers once it has. */
        const val TIMEOUT_MS = 60_000
    }
}

/** On a project's opening, its profiles get the rules' inspections the last `by` named. */
internal class ByRuleInstall : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (!BasedPythonProjectDetector.isPythonProject(project)) return
        val rules = ByRuleInspections.getInstance()
        rules.install(InspectionProfileManager.getInstance(), null)
        rules.install(InspectionProfileManager.getInstance(project), project)
        ByRuleConfiguration.getInstance(project)
    }
}

/**
 * What the project's current profile changes about the servers' rules, sent to `by` as its
 * `configuration.rules` ([ByRuleLevels.overrides]) and to `buff` as its `lint` selection
 * ([ByRuleLevels.buffSelection]), and the servers restarted when a profile change changes either,
 * since both read them once, at start.
 */
@Service(Service.Level.PROJECT)
internal class ByRuleConfiguration(private val project: Project) {

    /** What the running servers were started with. */
    private data class Sent(val by: Map<String, String>?, val buff: ByRuleLevels.BuffSelection?)

    @Volatile
    private var sent = Sent(null, null)

    init {
        project.messageBus.connect(project).subscribe(
            ProfileChangeAdapter.TOPIC,
            object : ProfileChangeAdapter {
                override fun profileChanged(profile: InspectionProfile) = pushIfChanged()
                override fun profileActivated(oldProfile: InspectionProfile?, profile: InspectionProfile?) = pushIfChanged()
            },
        )
    }

    private fun profile() = InspectionProjectProfileManager.getInstance(project).currentProfile

    private fun byNow() = ByRuleLevels.overrides(profile(), ByRuleInspections.getInstance().rules)

    private fun buffNow() = ByRuleLevels.buffSelection(profile(), ByRuleInspections.getInstance().inspected())

    /** The rules to send `by` now; remembered as what it was started with. */
    fun current(): Map<String, String> = byNow().also { sent = sent.copy(by = it) }

    /** The selection to send `buff` now; remembered as what it was started with. */
    fun currentBuff(): ByRuleLevels.BuffSelection = buffNow().also { sent = sent.copy(buff = it) }

    /** Restarts the servers when what to send differs from what a running server was started with. */
    fun pushIfChanged() {
        val before = sent
        val byChanged = before.by != null && byNow() != before.by
        val buffChanged = before.buff != null && buffNow() != before.buff
        if (byChanged || buffChanged) BasedPythonLspReloader.getInstance(project).onSettingsChanged()
    }

    companion object {
        fun getInstance(project: Project): ByRuleConfiguration = project.service()
    }
}
