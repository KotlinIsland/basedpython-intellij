package dev.basedpython.pycharm.run.test.failure

import jetbrains.buildServer.messages.serviceMessages.ServiceMessage
import jetbrains.buildServer.messages.serviceMessages.ServiceMessageTypes

/**
 * What `by`'s pytest reporter (`BY_TEST_REPORTER=teamcity`) sent for real failures, its service messages
 * only, with the project's directory written `$root` and a library's shortened to `/usr/lib/python3.15`.
 *
 * The probe's [TEST_FAIL] — an assert in a test, in a helper of the same file, a raise in another file of
 * the project ([CHECKS]) and in a library, a fixture that raised, a parametrized case and a method — was
 * run by a `by` built from main (4220896d8), which runs in place, [IN_PLACE], whose frames are relative
 * to the project, and by the released 0.0.3 (c2f7fc12b), which stages, [STAGED], whose frames are
 * absolute. A chained exception,
 * [TEST_CHAIN], and `test_other_file` were run in place in each `--tb` style, `TB_*`.
 */
internal object ByFailureOutputs {

    const val IN_PLACE = "in-place.txt"
    const val STAGED = "staged-0.0.3.txt"
    const val TB_LONG = "tb-long.txt"
    const val TB_SHORT = "tb-short.txt"
    const val TB_NATIVE = "tb-native.txt"
    const val TB_LINE = "tb-line.txt"

    const val TEST_FAIL = "test_fail.by.txt"
    const val TEST_CHAIN = "test_chain.by.txt"
    const val CHECKS = "checks.py.txt"

    /** The text of [name], with the project's directory at [root]. */
    fun text(name: String, root: String = ""): String {
        val stream = checkNotNull(javaClass.classLoader.getResourceAsStream("failure/$name")) { "failure/$name not on the test classpath" }
        return stream.reader(Charsets.UTF_8).use { it.readText() }.replace("\$root", root)
    }

    /** Each `testFailed` of [name], by its test's name. */
    fun failures(name: String, root: String): Map<String, ServiceMessage> =
        text(name, root).lineSequence()
            .mapNotNull { ServiceMessage.parse(it) }
            .filter { it.messageName == ServiceMessageTypes.TEST_FAILED }
            .associateBy { it.attributes.getValue("name") }
}
