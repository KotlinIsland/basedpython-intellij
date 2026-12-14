package dev.basedpython.pycharm.lsp.inlay

import com.intellij.codeInsight.daemon.impl.InlayHintsPassFactoryInternal
import com.intellij.codeInsight.daemon.impl.TestDaemonCodeAnalyzerImpl
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.util.Key
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * `workspace/inlayHint/refresh` from `by` reaches the hints this plugin draws: the platform's handler
 * still hears it, and every editor of the project forgets that its hints are up to date, which is
 * what makes the inlay pass run again on the daemon restart that follows.
 */
@TestFixtures
class ByInlayRefreshTest {

    private val fixture by codeInsightFixture()

    /**
     * The platform's own key for the PSI stamp the inlay pass last ran against; private to it, so
     * found by name, once its class has made it.
     */
    @Suppress("DEPRECATION", "UNCHECKED_CAST")
    private val stamp: Key<Long> by lazy { Key.findKeyByName("inlay.psi.modification.stamp") as Key<Long> }

    @Test
    fun `a refresh from by is passed on, and every editor's hints are asked for again`() {
        lateinit var editor: Editor
        runInEdtAndWait {
            fixture.configureByText("shapes.by", "x = 1\n")
            editor = fixture.editor
            InlayHintsPassFactoryInternal.putCurrentModificationStamp(editor, fixture.file)
        }
        assertNotNull(editor.getUserData(stamp))

        val platformRefreshes = AtomicInteger()
        val platform = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LspServerNotificationsHandler::class.java)) { _, method, _ ->
            if (method.name == "refreshInlayHints") platformRefreshes.incrementAndGet()
            CompletableFuture.completedFuture<Void>(null)
        } as LspServerNotificationsHandler

        ByInlayRefresh.Handler(fixture.project, platform).refreshInlayHints().get()
        assertEquals(1, platformRefreshes.get())

        assertForgotten(editor)
    }

    /**
     * A redraw the platform refuses is logged, and the next refresh is still heard.
     *
     * One thrown out of the service's loop ended it for the project's lifetime. In tests the light
     * project is shared by every class, so a redraw that reached the EDT in the middle of one test's
     * highlighting — where the test daemon refuses the restart — left this class's refresh unheard
     * whenever it ran later in the same JVM. Here the redraw reaches the EDT in the middle of the
     * passes for certain: it is asked for, and the EDT pumped until it has run, from the callback
     * the test daemon calls while it waits on them.
     */
    @Test
    fun `a redraw that fails is logged, and later refreshes are still heard`() {
        val refresh = ByInlayRefresh.getInstance(fixture.project)
        val logged = AtomicReference<Throwable>()
        val catching = object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
                logged.compareAndSet(null, t ?: AssertionError(message))
                return Action.NONE
            }
        }
        lateinit var editor: Editor
        runInEdtAndWait {
            fixture.configureByText("shapes.by", "x = 1\n")
            editor = fixture.editor
            val textEditor = TextEditorProvider.getInstance().getTextEditor(editor)
            LoggedErrorProcessor.executeWith<Throwable>(catching) {
                var asked = false
                TestDaemonCodeAnalyzerImpl(fixture.project).runPasses(fixture.file, editor.document, textEditor, IntArray(0), false, true) {
                    if (!asked) {
                        asked = true
                        refresh.request()
                        val deadline = System.nanoTime() + 10_000_000_000
                        while (logged.get() == null && System.nanoTime() < deadline) {
                            UIUtil.dispatchAllInvocationEvents()
                            Thread.sleep(1)
                        }
                    }
                }
            }
        }
        assertTrue(logged.get().toString().contains("not allowed during highlighting")) { "logged: ${logged.get()}" }

        runInEdtAndWait { InlayHintsPassFactoryInternal.putCurrentModificationStamp(editor, fixture.file) }
        assertNotNull(editor.getUserData(stamp))
        refresh.request()
        assertForgotten(editor)
    }

    /** That [editor] forgets its hints were up to date, within 10 s. */
    private fun assertForgotten(editor: Editor) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (editor.getUserData(stamp) != null && System.nanoTime() < deadline) {
            runInEdtAndWait { }
            Thread.sleep(10)
        }
        assertNull(editor.getUserData(stamp))
    }
}
