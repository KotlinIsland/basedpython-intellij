package dev.basedpython.pycharm.format

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.junit5.fixture.TestFixtures
import dev.basedpython.pycharm.lang.BasedPythonTokenTypes
import dev.basedpython.pycharm.lsp.ext.BuffFormatSampleParams
import dev.basedpython.pycharm.lsp.ext.BuffFormatSettings
import dev.basedpython.pycharm.testFramework.AnsweringClient
import dev.basedpython.pycharm.testFramework.AnsweringClient.Companion.answered
import dev.basedpython.pycharm.testFramework.AnsweringClient.Companion.failed
import dev.basedpython.pycharm.testFramework.codeInsightFixture
import dev.basedpython.pycharm.testFramework.onEdt
import dev.basedpython.pycharm.testFramework.withLocksForbidden
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The basedpython code style page's preview is the sample as `buff/formatSample` formats it, and
 * nothing else: not the sample unformatted while `buff` is asked, and nothing at all from a `buff`
 * without the request.
 */
@TestFixtures
class BuffFormatPreviewTest {

    private val fixture by codeInsightFixture()

    private val disposable: Disposable = Disposer.newDisposable()

    @AfterEach
    fun releasePreview() = onEdt { Disposer.dispose(disposable) }

    private val buff = BuffFormatSettings(
        lineLength = 100,
        indentWidth = 2,
        indentStyle = "space",
        quoteStyle = "single",
        lineEnding = "cr-lf",
        configurationFile = null,
    )

    /** What a `buff` with [buff]'s settings could make of a sample, with the line ending they name. */
    private val formatted = "def greet(name):\r\n  return f'Hello, {name}!'\r\n"

    private fun file(name: String): VirtualFile = fixture.configureByText(name, "x = 1\n").virtualFile

    private suspend fun waitUntil(what: String, condition: () -> Boolean) {
        withTimeout(10.seconds) {
            while (!condition()) delay(10.milliseconds)
        }
        assertTrue(condition(), what)
    }

    @Test
    fun `the preview shows buff's answer, with the margin at buff's line length`() = onEdt {
        val file = file("a.by")
        val client = AnsweringClient(fixture.project) { answered(formatted) }
        val preview = BuffFormatPreview(disposable)

        preview.update(fixture.project, client, file, buff, ModalityState.nonModal())
        waitUntil("buff's answer is shown") { preview.component.isVisible }

        assertEquals("def greet(name):\n  return f'Hello, {name}!'\n", preview.editor.document.text)
        assertEquals(100, preview.editor.settings.getRightMargin(null))
        assertEquals(2, preview.editor.settings.getTabSize(null))
        assertTrue(preview.editor.settings.isWhitespacesShown)
        assertTrue(preview.editor.isViewer)
        val params = client.sentParams.single() as BuffFormatSampleParams
        assertEquals(BUFF_CODE_SAMPLE, params.text)
        assertEquals(client.getDocumentIdentifier(file).uri, params.textDocument.uri)
    }

    @Test
    fun `buff is asked again when the settings it resolved change, and not on a refresh`() = onEdt {
        val file = file("b.by")
        val client = AnsweringClient(fixture.project) { answered(formatted) }
        val preview = BuffFormatPreview(disposable)

        preview.update(fixture.project, client, file, buff, ModalityState.nonModal())
        waitUntil("buff's answer is shown") { preview.component.isVisible }
        preview.update(fixture.project, client, file, buff, ModalityState.nonModal())
        assertEquals(1, client.requests.get())

        preview.update(fixture.project, client, file, buff.copy(lineLength = 120), ModalityState.nonModal())
        waitUntil("the margin follows the new line length") { preview.editor.settings.getRightMargin(null) == 120 }
        assertEquals(2, client.requests.get())
    }

    @Test
    fun `nothing is shown while buff is asked, not the sample unformatted`() = onEdt {
        val file = file("c.by")
        val answer = CompletableFuture<String?>()
        val client = AnsweringClient(fixture.project) { answer }
        val preview = BuffFormatPreview(disposable)

        preview.update(fixture.project, client, file, buff, ModalityState.nonModal())
        waitUntil("buff is asked") { client.requests.get() == 1 }
        delay(100.milliseconds)
        assertFalse(preview.component.isVisible)
        assertEquals("", preview.editor.document.text)

        answer.complete(formatted)
        waitUntil("buff's answer is shown") { preview.component.isVisible }
    }

    @Test
    fun `a buff without the request shows no preview, and the one shown before goes`() = onEdt {
        val file = file("d.by")
        var unknown = false
        val client = AnsweringClient(fixture.project) {
            if (unknown) failed(ResponseErrorCode.MethodNotFound) else answered(formatted)
        }
        val preview = BuffFormatPreview(disposable)
        preview.update(fixture.project, client, file, buff, ModalityState.nonModal())
        waitUntil("buff's answer is shown") { preview.component.isVisible }

        unknown = true
        preview.update(fixture.project, client, file, buff.copy(quoteStyle = "double"), ModalityState.nonModal())
        waitUntil("the preview is hidden") { !preview.component.isVisible }
        assertEquals(2, client.requests.get())
    }

    @Test
    fun `a null answer shows no preview`() = onEdt {
        val file = file("e.by")
        val client = AnsweringClient(fixture.project) { answered(null) }
        val preview = BuffFormatPreview(disposable)
        preview.update(fixture.project, client, file, buff, ModalityState.nonModal())
        waitUntil("buff is asked") { client.requests.get() == 1 }
        delay(100.milliseconds)
        assertFalse(preview.component.isVisible)
        assertEquals("", preview.editor.document.text)
    }

    @Test
    fun `no server to ask hides the preview`() = onEdt {
        val file = file("f.by")
        val client = AnsweringClient(fixture.project) { answered(formatted) }
        val preview = BuffFormatPreview(disposable)
        preview.update(fixture.project, client, file, buff, ModalityState.nonModal())
        waitUntil("buff's answer is shown") { preview.component.isVisible }

        preview.update(fixture.project, null, file, buff, ModalityState.nonModal())
        assertFalse(preview.component.isVisible)
    }

    /** What the platform asks of the preview while it lays the page out and paints it. */
    @Test
    fun `the preview is highlighted as basedpython, and laid out without a lock`() = onEdt {
        val file = file("g.by")
        val client = AnsweringClient(fixture.project) { answered(BUFF_CODE_SAMPLE) }
        val preview = BuffFormatPreview(disposable)
        preview.update(fixture.project, client, file, buff, ModalityState.nonModal())
        waitUntil("buff's answer is shown") { preview.component.isVisible }

        val tokens = withLocksForbidden {
            preview.component.preferredSize
            val iterator = preview.editor.highlighter.createIterator(0)
            buildList<IElementType> {
                while (!iterator.atEnd()) {
                    add(iterator.tokenType)
                    iterator.advance()
                }
            }
        }
        assertTrue(BasedPythonTokenTypes.STRING in tokens, tokens.toString())
        assertTrue(BasedPythonTokenTypes.KEYWORD in tokens, tokens.toString())
    }
}
