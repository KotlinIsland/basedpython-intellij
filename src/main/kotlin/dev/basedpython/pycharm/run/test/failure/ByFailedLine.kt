package dev.basedpython.pycharm.run.test.failure

import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.run.model.nodeNames

/** Where a frame is in the project: its [file], its path as a key writes it, and whether it is the project's own code. */
internal data class ByPlacedFrame(val file: VirtualFile, val path: String, val own: Boolean)

/**
 * What the platform's `TestStateStorage` keeps of a failed test, for the editor to mark: the fields of
 * its `Record` that the SM runner fills from the console properties' stack trace parser.
 *
 * @property failedLine the 1-based line in the test's own file where the test itself was when it failed:
 *   the deepest frame of that file in the test's function, which is where Kotlin marks a failure — the
 *   assert, or the call that failed further down; -1 when no frame is, as for a fixture that failed
 * @property failedMethod the test's function
 * @property errorMessage what the test failed with
 * @property topLine the deepest frame in the project's own code, as [frameLine] writes it: where it
 *   was raised when that is the project's, else the last of the project's code before it left for a
 *   library; null when none is
 */
internal data class ByFailedLine(val failedLine: Int, val failedMethod: String?, val errorMessage: String?, val topLine: String?) {

    /** The file [topLine] names, as a key writes it. */
    val topPath: String? get() = topLine?.let(::parseFrameLine)?.first

    companion object {

        /** Nothing to mark: a failure with no frames, or none in the project. */
        fun unplaced(message: String?): ByFailedLine = ByFailedLine(-1, null, message, null)

        /**
         * What is kept of [failure], the failure of the test `by/testItems` gives [testId] in [testFile];
         * [place] says where a frame is in the project, null for a frame of no file the project holds.
         *
         * A test is found in its file by its function, which every traceback style but `line` names: a
         * parametrized case's is its name without its parameters, a method's its own. When no frame says
         * its function, the outermost frame in the file is the test, since pytest cuts a traceback to
         * start at the test function. A failure of the file itself, a module that could not be collected,
         * is at the deepest frame in it.
         */
        fun of(failure: ByTestFailure, testFile: VirtualFile?, testId: String?, place: (ByTestFrame) -> ByPlacedFrame?): ByFailedLine {
            val placed = failure.frames.mapNotNull { frame -> place(frame)?.let { frame to it } }
            val inFile = placed.filter { it.second.file == testFile }.map { it.first }
            val function = testFunction(testId)
            val failed = when {
                testId == null -> inFile.lastOrNull()
                inFile.all { it.function == null } -> inFile.firstOrNull()
                else -> inFile.lastOrNull { it.function == function }
            }
            val top = placed.lastOrNull { it.second.own }
            return ByFailedLine(
                failedLine = failed?.line ?: -1,
                failedMethod = function,
                errorMessage = failure.message,
                topLine = top?.let { (frame, where) -> frameLine(where.path, frame.line) },
            )
        }

        /** The function of the test a `by/testItems` id names: `test_x` of `TestA::test_x[two]`. */
        fun testFunction(testId: String?): String? =
            testId?.let(::nodeNames)?.lastOrNull()?.substringBefore('[')?.trim()?.takeIf { it.isNotEmpty() }

        /** A frame as [topLine] keeps it: `tests/test_x.by:12`, its file as a key writes it. */
        fun frameLine(path: String, line: Int): String = "$path:$line"

        /** A [frameLine] taken apart, or null when [text] is none: an older record's, or empty. */
        fun parseFrameLine(text: String?): Pair<String, Int>? {
            if (text.isNullOrEmpty()) return null
            val colon = text.lastIndexOf(':')
            if (colon <= 0) return null
            val line = text.substring(colon + 1).toIntOrNull()?.takeIf { it > 0 } ?: return null
            return text.substring(0, colon) to line
        }
    }
}
