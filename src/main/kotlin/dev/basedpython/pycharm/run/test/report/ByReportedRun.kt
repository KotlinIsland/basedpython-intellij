package dev.basedpython.pycharm.run.test.report

import com.intellij.openapi.vfs.VirtualFile

/**
 * The console properties of a run `by`'s reporter can speak for: what it said of each test beyond the
 * standard messages is kept in [reports], for as long as the run's console keeps these properties.
 */
internal interface ByReportedRun {
    val reports: ByTestRunReports

    /** The file of the project a path of `by`'s report names: relative to the project, or absolute, a run target's made this machine's. */
    fun file(path: String): VirtualFile?

    /** The directory an absolute path of `by`'s report names, as the session's rootdir, a run target's made this machine's. */
    fun directory(path: String): VirtualFile?
}
