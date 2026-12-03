package dev.basedpython.pycharm.run.test.report

/**
 * The console properties of a run `by`'s reporter can speak for: what it said of each test beyond the
 * standard messages is kept in [reports], for as long as the run's console keeps these properties.
 */
internal interface ByReportedRun {
    val reports: ByTestRunReports
}
