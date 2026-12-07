package dev.basedpython.pycharm.run.model

import com.google.gson.JsonElement
import dev.basedpython.pycharm.lsp.ext.ByTestFileReply
import dev.basedpython.pycharm.lsp.ext.ByTestItemReply
import dev.basedpython.pycharm.lsp.ext.ByTestItemsResponse
import dev.basedpython.pycharm.run.test.ByTestCollection
import dev.basedpython.pycharm.run.test.ByTestRunner
import java.util.concurrent.atomic.AtomicLong

/**
 * The project's tests as `by/testItems` said them, put together from answers about the whole project
 * and answers about one file, each file from whichever answer about it is newer.
 *
 * ## Which answer is newer
 *
 * The one whose request went out later: `by` answers a request from what it had been told before it,
 * and the platform sends an edit before any request made after it, so a request sent later answers
 * about the same text or newer. Answers can come back in any order, though — a project-wide one
 * classifies every test file and a per-file one only its own — so each request takes a number from
 * [issue] as it is sent, and an answer is kept only where nothing from a later request is held:
 *
 *  - a project-wide answer replaces every file but those a per-file answer from after it has said;
 *  - a per-file answer replaces its file unless a project-wide or per-file answer from after it has.
 *
 * A file a per-file answer says has no tests is held as such, so an older project-wide answer that
 * still lists it does not bring its tests back.
 *
 * The [Status] goes the same way, from either kind of answer: whether pytest is collecting and why it
 * cannot are the server's now, not one file's. What pytest refused that is no file's comes only with
 * the whole project.
 */
internal class ByTestAnswers<K : Any, A : Any, E : Any> {

    /** Whether pytest is collecting, and why it cannot when it cannot. */
    data class Status(val collecting: Boolean = false, val unavailable: String? = null)

    /** What is held: each file's answer, the [Status], and the errors that are no file's. */
    data class Snapshot<K, A, E>(val files: Map<K, A>, val status: Status, val errors: List<E>)

    private class Held<A>(val issued: Long, val answer: A)

    private val issued = AtomicLong()

    private var files: Map<K, Held<A>> = emptyMap()
    private var projectIssued = NONE
    private var status = Status()
    private var statusIssued = NONE
    private var errors: List<E> = emptyList()

    /** Whether a project-wide answer has been taken: until then, what is held is a few files' at most. */
    @get:Synchronized
    val hasProjectAnswer: Boolean get() = projectIssued != NONE

    /** The number of a request about to be sent; later requests get larger ones. Any thread. */
    fun issue(): Long = issued.incrementAndGet()

    /**
     * Takes the project-wide answer to the request numbered [issued]; false when it changed nothing,
     * since a project-wide answer that is older than one already taken changes nothing.
     */
    @Synchronized
    fun project(issued: Long, answers: Map<K, A>, status: Status, errors: List<E>): Boolean {
        if (issued < projectIssued) return false
        val before = snapshot()
        val next = LinkedHashMap<K, Held<A>>()
        for ((file, answer) in answers) next[file] = Held(issued, answer)
        // A file's own answer from a request sent after this one is newer than this, whatever it says.
        for ((file, held) in files) if (held.issued > issued) next[file] = held
        files = next
        projectIssued = issued
        takeStatus(issued, status)
        this.errors = errors
        return snapshot() != before
    }

    /**
     * Takes the answer about [file] to the request numbered [issued], [answer] being what it says
     * about it, and [status] when it says one; false when it changed nothing, since an answer older
     * than what is held for the file changes nothing.
     */
    @Synchronized
    fun file(issued: Long, file: K, answer: A, status: Status?): Boolean {
        val held = files[file]?.issued ?: projectIssued
        if (issued < held) return false
        val before = snapshot()
        files = files + (file to Held(issued, answer))
        if (status != null) takeStatus(issued, status)
        return snapshot() != before
    }

    @Synchronized
    fun snapshot(): Snapshot<K, A, E> = Snapshot(files.mapValues { it.value.answer }, status, errors)

    /** Forgets everything, as a project that has not been answered about yet. */
    @Synchronized
    fun clear() {
        files = emptyMap()
        projectIssued = NONE
        status = Status()
        statusIssued = NONE
        errors = emptyList()
    }

    private fun takeStatus(issued: Long, status: Status) {
        if (issued < statusIssued) return
        this.status = status
        statusIssued = issued
    }

    private companion object {
        const val NONE = -1L
    }
}

/** One file's part of a `by/testItems` answer. */
internal data class ByTestFileAnswer(
    /**
     * Its tests, and the classes they are collected under, as `by` gave them: an `error` item among them
     * is kept but not [ByTestItem.runnable], so nothing walks it as a test; [errors] says what it says.
     */
    val items: List<ByTestItem>,
    val runner: ByTestRunner?,
    /**
     * Whether its text differs from the text pytest collected it from: edited since, saved or not, until
     * a collection catches up. Only ever of a file pytest collected: one `by` read is read from the
     * editor's text.
     */
    val unsaved: Boolean,
    /** What pytest refused to collect in it. */
    val errors: List<ByTestFileError>,
) {
    companion object {
        /** A file `by` says nothing about: it holds no tests. */
        val NONE = ByTestFileAnswer(emptyList(), null, unsaved = false, errors = emptyList())

        fun of(reply: ByTestFileReply): ByTestFileAnswer = ByTestFileAnswer(
            items = reply.tests.map(ByTestItem::of),
            runner = ByTestRunner.of(reply.runner),
            // A `by` from before `source` gives none, and what it gives is its own reading.
            unsaved = reply.unsaved && reply.source == ByTestCollection.PYTEST.id,
            errors = reply.tests.errors(collected = reply.source == ByTestCollection.PYTEST.id),
        )

        private fun List<ByTestItemReply>.errors(collected: Boolean): List<ByTestFileError> = flatMap { item ->
            if (item.kind == ERROR) {
                listOf(ByTestFileError(item.message ?: item.name.orEmpty(), item.range?.start?.line, item.summary?.takeIf { it.isNotBlank() }, collected))
            } else {
                item.children.errors(collected)
            }
        }.filter { it.message.isNotBlank() }
    }
}

/**
 * Something pytest refused to collect in a file: its report, the 0-based [line] of the file the error
 * was raised at, where `by` gives one, which is where the tree takes the user, and the one line of the
 * report that says what went wrong, where `by` picks one ([dev.basedpython.pycharm.lsp.ext.ByTestItemReply.summary]).
 *
 * [collected] when pytest's collection reported it (the file's `source` is `pytest`), so that collection
 * failed and wrote why; false when `by`'s reading of the text proves pytest would refuse the file
 * (`by check`'s `invalid-parametrize` and the like), which nothing collected.
 */
internal data class ByTestFileError(val message: String, val line: Int? = null, val summary: String? = null, val collected: Boolean = true)

/**
 * Something pytest refused to collect that `by` gives no file's tests for, the file it names, if any,
 * and its [summary] line, as [ByTestFileError]'s.
 */
internal data class ByTestTopError<F>(val file: F?, val message: String, val summary: String? = null)

/** The [ByTestAnswers.Status] a `by/testItems` answer gives; nothing, from a `by` from before it. */
internal fun ByTestItemsResponse?.status(): ByTestAnswers.Status =
    ByTestAnswers.Status(collecting = this?.collecting == true, unavailable = this?.collectionUnavailable?.takeIf { it.isNotBlank() })

/**
 * The errors with no file's tests in a `by/testItems` answer: each a string, or an object with a
 * `message` (or `name`) and perhaps a `uri`, which [fileAt] resolves, and a `summary`. Anything else is
 * skipped rather than failing the answer.
 */
internal fun <F> ByTestItemsResponse.topErrors(fileAt: (String) -> F?): List<ByTestTopError<F>> = errors.mapNotNull { error ->
    when {
        error.isJsonPrimitive -> error.asString.takeIf { it.isNotBlank() }?.let { ByTestTopError(null, it) }
        error.isJsonObject -> {
            val fields = error.asJsonObject
            val message = (fields.string("message") ?: fields.string("name"))?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ByTestTopError(fields.string("uri")?.let(fileAt), message, fields.string("summary")?.takeIf { it.isNotBlank() })
        }
        else -> null
    }
}

private fun com.google.gson.JsonObject.string(name: String): String? =
    get(name)?.takeIf(JsonElement::isJsonPrimitive)?.asString

private const val ERROR = "error"
