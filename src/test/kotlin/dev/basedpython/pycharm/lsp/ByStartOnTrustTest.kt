package dev.basedpython.pycharm.lsp

import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.ide.trustedProjects.TrustedProjectsLocator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.settings.BasedPythonSettings
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import kotlinx.coroutines.delay
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * `by` is started when a project opened untrusted is trusted: the platform starts no server in a project
 * that is not trusted, and nothing asked again once it was (measured: no `by` 20 s after trusting one).
 * Through the topic, so the listener's registration is tested too.
 */
@TestFixtures
class ByStartOnTrustTest {

    private val fixture by codeInsightFixture()
    private val project get() = fixture.project
    private val starts get() = project.service<ByStarts>()

    private val started = CopyOnWriteArrayList<Project>()

    @AfterEach
    fun reset() = onEdt {
        starts.startWith(null)
        BasedPythonSettings.getInstance(project).byEnabled = true
    }

    @Test
    fun `trusting a project by serves starts by`() = onEdt {
        fixture.addFileToProject("main.by", "x = 1\n")
        starts.startWith { started += it }

        trusted()

        val since = TimeSource.Monotonic.markNow()
        while (started.isEmpty() && since.elapsedNow() < 10.seconds) delay(10.milliseconds)
        assertEquals(listOf(project), started.toList())
    }

    @Test
    fun `trusting a project by does not serve starts nothing`() = onEdt {
        fixture.addFileToProject("main.by", "x = 1\n")
        BasedPythonSettings.getInstance(project).byEnabled = false
        starts.startWith { started += it }

        trusted()

        delay(500.milliseconds)
        assertEquals(emptyList<Project>(), started.toList())
    }

    /**
     * A trust given by path names no project: `TrustedProjects.setProjectTrusted(Path, …)` told the
     * located project with none in it, and the overload taking a project not at all (measured).
     */
    @Test
    fun `trusting the path a project is at starts by`() = onEdt {
        fixture.addFileToProject("main.by", "x = 1\n")
        starts.startWith { started += it }
        val base = Path.of(checkNotNull(project.basePath))

        ApplicationManager.getApplication().messageBus.syncPublisher(TrustedProjectsListener.TOPIC)
            .onProjectTrusted(TrustedProjectsLocator.locateProject(base, null))

        val since = TimeSource.Monotonic.markNow()
        while (started.isEmpty() && since.elapsedNow() < 10.seconds) delay(10.milliseconds)
        assertEquals(listOf(project), started.toList())
    }

    private fun trusted() =
        ApplicationManager.getApplication().messageBus.syncPublisher(TrustedProjectsListener.TOPIC)
            .onProjectTrusted(TrustedProjectsLocator.locateProject(project))
}
