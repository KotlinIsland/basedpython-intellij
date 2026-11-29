package dev.basedpython.pycharm.run.model

import com.google.gson.Gson
import dev.basedpython.pycharm.lsp.ext.ByTestFileReply
import dev.basedpython.pycharm.lsp.ext.ByTestItemReply
import dev.basedpython.pycharm.lsp.ext.ByTestItemsResponse
import dev.basedpython.pycharm.run.test.ByTestRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.junit.jupiter.api.Test

/**
 * How answers about the whole project and answers about one file are put together when they come back
 * in another order than they were asked in, and how one file's part of an answer is read.
 */
class ByTestAnswersTest {

    private val answers = ByTestAnswers<String, String, String>()
    private val none = ByTestAnswers.Status()

    @Test
    fun `a project-wide answer asked before a file's does not overwrite it`() {
        answers.project(answers.issue(), mapOf("a" to "a0", "b" to "b0"), none, emptyList())
        val project = answers.issue()
        val file = answers.issue()
        // The file's answer comes first, the project's — classifying every file — after it.
        assertTrue(answers.file(file, "a", "a typed", none))
        answers.project(project, mapOf("a" to "a1", "b" to "b1"), none, emptyList())
        assertEquals(mapOf("a" to "a typed", "b" to "b1"), answers.snapshot().files)
    }

    @Test
    fun `a file's answer asked before a project-wide one does not overwrite it`() {
        val file = answers.issue()
        val project = answers.issue()
        answers.project(project, mapOf("a" to "a1"), none, emptyList())
        assertFalse(answers.file(file, "a", "a stale", none))
        assertEquals(mapOf("a" to "a1"), answers.snapshot().files)
    }

    @Test
    fun `a file's answer asked before a project-wide one that dropped the file does not bring it back`() {
        answers.project(answers.issue(), mapOf("a" to "a0"), none, emptyList())
        val file = answers.issue()
        answers.project(answers.issue(), emptyMap(), none, emptyList())
        assertFalse(answers.file(file, "a", "a stale", none))
        assertEquals(emptyMap<String, String>(), answers.snapshot().files)
    }

    @Test
    fun `of two answers about a file, the one asked later stands whichever comes first`() {
        answers.project(answers.issue(), mapOf("a" to "a0"), none, emptyList())
        val first = answers.issue()
        val second = answers.issue()
        assertTrue(answers.file(second, "a", "second", none))
        assertFalse(answers.file(first, "a", "first", none))
        assertEquals("second", answers.snapshot().files["a"])
    }

    @Test
    fun `an older project-wide answer than one taken changes nothing`() {
        val older = answers.issue()
        val newer = answers.issue()
        answers.project(newer, mapOf("a" to "new"), none, listOf("new error"))
        assertFalse(answers.project(older, mapOf("a" to "old"), none, listOf("old error")))
        assertEquals(mapOf("a" to "new"), answers.snapshot().files)
        assertEquals(listOf("new error"), answers.snapshot().errors)
    }

    @Test
    fun `an answer that says what is held already changes nothing`() {
        answers.project(answers.issue(), mapOf("a" to "a0"), none, emptyList())
        assertFalse(answers.file(answers.issue(), "a", "a0", none))
        assertFalse(answers.project(answers.issue(), mapOf("a" to "a0"), none, emptyList()))
    }

    @Test
    fun `whether pytest is collecting comes from the newest answer of either kind, its errors only with the project`() {
        answers.project(answers.issue(), mapOf("a" to "a0"), ByTestAnswers.Status(collecting = true), listOf("conftest broke"))
        answers.file(answers.issue(), "a", "a1", ByTestAnswers.Status(collecting = false, unavailable = "no pytest"))
        val held = answers.snapshot()
        assertEquals(ByTestAnswers.Status(collecting = false, unavailable = "no pytest"), held.status)
        assertEquals(listOf("conftest broke"), held.errors)
    }

    @Test
    fun `nothing is a project-wide answer until one comes`() {
        answers.file(answers.issue(), "a", "a0", none)
        assertFalse(answers.hasProjectAnswer)
        answers.project(answers.issue(), emptyMap(), none, emptyList())
        assertTrue(answers.hasProjectAnswer)
        // Asked before the project-wide answer, which says the file holds none.
        assertEquals(emptyMap<String, String>(), answers.snapshot().files)
    }

    // ---- one file's part of an answer ------------------------------------------------------------

    private fun item(
        name: String,
        kind: String = "function",
        message: String? = null,
        children: List<ByTestItemReply> = emptyList(),
        line: Int? = null,
    ) = ByTestItemReply(
        name = name,
        kind = kind,
        id = name,
        children = children,
        message = message,
        range = line?.let { Range(Position(it, 0), Position(it + 1, 0)) },
    )

    @Test
    fun `an error item is no test, and says what pytest refused`() {
        val reply = ByTestFileReply(
            uri = "file:///p/test_a.py",
            tests = listOf(
                item("test_ok"),
                item("ImportError", kind = "error", message = "No module named 'nope'", line = 3),
                item("TestA", kind = "class", children = listOf(item("test_b"), item("bad", kind = "error"))),
            ),
            source = "pytest",
        )
        val answer = ByTestFileAnswer.of(reply)
        // Kept, as every item of a kind that is not run is, but never walked as a test.
        assertEquals(listOf("test_ok", "TestA"), answer.items.filter { it.runnable }.map { it.name })
        assertEquals(listOf("test_ok", "TestA", "test_b"), answer.items.walk().map { it.name }.toList())
        assertEquals(listOf("test_b"), answer.items.single { it.isClass }.runnableChildren.map { it.name })
        // Each at the line pytest's report says it was raised at, where `by` gives one.
        assertEquals(listOf(ByTestFileError("No module named 'nope'", 3), ByTestFileError("bad")), answer.errors)
    }

    @Test
    fun `a file is unsaved only where pytest collected it, and an answer naming no source is by's reading`() {
        assertTrue(ByTestFileAnswer.of(ByTestFileReply(source = "pytest", unsaved = true)).unsaved)
        assertFalse(ByTestFileAnswer.of(ByTestFileReply(source = "static", unsaved = true)).unsaved)
        assertFalse(ByTestFileAnswer.of(ByTestFileReply(unsaved = true)).unsaved)
    }

    /** What `by` 0.0.3 answered about `tests/test_calc.py` of the probe project, none of the new fields in it. */
    @Test
    fun `an answer from a by from before the collection fields reads as it did`() {
        val recorded = """{"files": [{"runner": "pytest", "tests": [{"children": [], "id": "test_overridden", "kind": "function",
            "name": "test_overridden", "range": {"end": {"character": 29, "line": 4}, "start": {"character": 0, "line": 3}},
            "selectionRange": {"end": {"character": 19, "line": 3}, "start": {"character": 4, "line": 3}}}],
            "uri": "file:///p/tests/test_calc.py"}]}"""
        val reply = Gson().fromJson(recorded, ByTestItemsResponse::class.java)
        val answer = ByTestFileAnswer.of(reply.files.single())
        assertEquals(listOf("test_overridden"), answer.items.map { it.name })
        assertEquals(ByTestRunner.PYTEST, answer.runner)
        assertFalse(answer.unsaved)
        assertEquals(emptyList<ByTestFileError>(), answer.errors)
        assertEquals(ByTestAnswers.Status(), reply.status())
        assertEquals(emptyList<ByTestTopError<String>>(), reply.topErrors { it })
    }

    @Test
    fun `an error with no file's tests is read as a string or as an object`() {
        val reply = Gson().fromJson(
            """{"collecting": true, "collectionUnavailable": "pytest is not installed", "errors": [
                "conftest.py: boom", {"message": "ERROR collecting tests/test_x.py", "uri": "file:///p/tests/test_x.py"},
                {"name": "no message field"}, {"nothing": 1}, 3]}""",
            ByTestItemsResponse::class.java,
        )
        assertEquals(ByTestAnswers.Status(collecting = true, unavailable = "pytest is not installed"), reply.status())
        val errors = reply.topErrors { it.substringAfterLast('/') }
        assertEquals(
            listOf(
                ByTestTopError(null, "conftest.py: boom"),
                ByTestTopError("test_x.py", "ERROR collecting tests/test_x.py"),
                ByTestTopError(null, "no message field"),
                // A number is a primitive too, and is read as its text rather than failing the answer.
                ByTestTopError(null, "3"),
            ),
            errors,
        )
        assertNull(null.status().unavailable)
    }

    /**
     * The line of pytest's report that says what went wrong is `by`'s to pick, as `summary` beside the
     * report in `message`. Made up, for the shapes no recorded answer has: a blank summary, an error
     * that is a string, and an answer without the field, as a `by` from before `dbe0f03f5` gives.
     */
    @Test
    fun `an error's summary is read where by gives one, of a file's error and of one that is no file's`() {
        val report = "ImportError while importing test module '/p/tests/test_x.py'.\nTraceback:\nE   ImportError: No module named 'x'"
        val reply = Gson().fromJson(
            """{"files": [{"uri": "file:///p/tests/test_x.py", "source": "pytest", "tests": [
                  {"name": "test_x.py", "kind": "error", "message": ${Gson().toJson(report)}, "summary": "ImportError: No module named 'x'"},
                  {"name": "other", "kind": "error", "message": "no summary here"},
                  {"name": "blank", "kind": "error", "message": "blank summary", "summary": " "}]}],
                "errors": [
                  {"message": "ERROR: usage: pytest [options]\nerror: unrecognized arguments: --nope", "summary": "error: unrecognized arguments: --nope"},
                  {"message": "conftest.py: boom"}, "a string has none"]}""",
            ByTestItemsResponse::class.java,
        )

        assertEquals(
            listOf(
                ByTestFileError(report, summary = "ImportError: No module named 'x'"),
                ByTestFileError("no summary here"),
                ByTestFileError("blank summary"),
            ),
            ByTestFileAnswer.of(reply.files.single()).errors,
        )
        assertEquals(
            listOf(
                ByTestTopError(null, "ERROR: usage: pytest [options]\nerror: unrecognized arguments: --nope", "error: unrecognized arguments: --nope"),
                ByTestTopError(null, "conftest.py: boom"),
                ByTestTopError(null, "a string has none"),
            ),
            reply.topErrors<String> { it },
        )
    }

    /**
     * What a real `by` sends ([ByReplies.errorProbe]), recorded from main at `dbe0f03f5`, the first to
     * send `summary`, with pytest 9.2.0: each error's summary is read as it gave it, and its whole
     * report as its message, of a file's error and of one that is no file's. A module-level
     * `pytest.skip` and a module imported as another of the same basename have none.
     */
    @Test
    fun `each error of a real by's answer is read with the summary it gave`() {
        fun fileErrors(name: String): Map<String, List<Pair<String?, String>>> {
            val probe = ByReplies.errorProbe(name)
            return probe.answer.files
                .map { probe.pathOf(checkNotNull(it.uri)) to ByTestFileAnswer.of(it).errors }
                .filter { it.second.isNotEmpty() }
                .associate { (path, errors) -> path to errors.map { it.summary to it.message.lines().last() } }
        }

        assertEquals(
            mapOf(
                "tests/test_broken.py" to listOf(
                    "ModuleNotFoundError: No module named 'a_module_that_does_not_exist'" to "E   ModuleNotFoundError: No module named 'a_module_that_does_not_exist'",
                ),
                "tests/test_noarg.py" to listOf(
                    "Failed: In tests/test_noarg.py::test_c: function uses no argument 'x'" to "In tests/test_noarg.py::test_c: function uses no argument 'x'",
                ),
                "tests/test_skip.py" to listOf(
                    null to "Using pytest.skip outside of a test will skip the entire module. If that's your intention, pass `allow_module_level=True`. " +
                        "If you want to skip a specific test or an entire class, use the @pytest.mark.skip or @pytest.mark.skipif decorators.",
                ),
                "tests/test_syntax.py" to listOf("SyntaxError: invalid syntax" to "E   SyntaxError: invalid syntax"),
                "tests/two/test_dup.py" to listOf(null to "HINT: remove __pycache__ / .pyc files and/or use a unique basename for your test file modules"),
            ),
            fileErrors("errors"),
        )
        assertTrue(ByReplies.errorProbe("errors").answer.errors.isEmpty())
        // Read from the text, `by check`'s report is the message and the summary both.
        assertEquals(
            mapOf("tests/test_noarg.py" to listOf("`test_c` uses no argument `x` to parametrize" to "`test_c` uses no argument `x` to parametrize")),
            fileErrors("errors-static"),
        )

        fun topErrors(name: String) = ByReplies.errorProbe(name).answer.topErrors<String> { it }.map { it.file to it.summary }
        assertEquals(listOf(null to "Wrong expression passed to '-k': bad (: at column 6: expected identifier; got end of input"), topErrors("bad-k"))
        assertEquals(listOf(null to "Unknown config option: no_such_key"), topErrors("strict-config"))
        assertEquals(listOf(null to "RuntimeError: a hook failed on purpose"), topErrors("hook-raises"))
        val hook = ByReplies.errorProbe("hook-raises").answer.topErrors<String> { it }.single().message
        assertTrue(hook.startsWith("Traceback (most recent call last):") && hook.endsWith("\nRuntimeError: a hook failed on purpose"), hook)

        // An option pytest does not take stops it before it collects: no error, but why it cannot.
        val unknown = ByReplies.errorProbe("unknown-option").answer
        assertEquals(emptyList<ByTestTopError<String>>(), unknown.topErrors<String> { it })
        assertTrue(unknown.files.all { file -> ByTestFileAnswer.of(file).errors.isEmpty() })
        assertEquals(
            "pytest stopped before it collected anything: unrecognized arguments: --nope",
            unknown.status().unavailable?.lines()?.first(),
        )
    }
}
