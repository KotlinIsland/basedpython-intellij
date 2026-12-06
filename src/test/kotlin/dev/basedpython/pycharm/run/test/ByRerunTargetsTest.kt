package dev.basedpython.pycharm.run.test

import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.SMTestProxy.SMRootTestProxy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Rerun Failed Tests runs the failed tests' pytest node ids — the ids pytest reported, which are what
 * the configuration's paths take: the `metainfo` `by`'s test reporter gives each test, or, read from
 * pytest's `-v` lines, the `by_test://` URL the results tree carries.
 */
class ByRerunTargetsTest {

    @Test
    fun `each failed test's node id, once, in order`() {
        val urls = listOf(
            "by_test://tests/test_geometry.py::TestClassify::test_square",
            "by_test://tests/test_geometry.py::test_add[1-2]",
            "by_test://tests/test_geometry.py::TestClassify::test_square",
        )

        assertEquals(
            listOf("tests/test_geometry.py::TestClassify::test_square", "tests/test_geometry.py::test_add[1-2]"),
            ByRerunTargets.nodeIds(urls.map { ByRerunTargets.nodeId(it, null) }),
        )
    }

    @Test
    fun `the reporter's node id, not its location`() {
        assertEquals(
            "tests/test_k.py::TestGroup::test_in_class",
            ByRerunTargets.nodeId("file:///p/tests/test_k.by:22", "tests/test_k.py::TestGroup::test_in_class"),
        )
    }

    /**
     * Several nodes selected in a run's tree run by their node ids: a file and a test of another file
     * by theirs, a test under the selected file by the file, a subtest by its test, and the root, which
     * is every test of the run, as the run's own targets.
     */
    @Test
    fun `selected nodes run by their node ids, but for those a selected node above them runs already`() {
        val root = SMRootTestProxy()
        fun SMTestProxy.child(name: String, suite: Boolean, nodeId: String?): SMTestProxy =
            SMTestProxy(name, suite, null, nodeId, false).also(::addChild)
        val fileA = root.child("test_a.py", suite = true, "tests/test_a.py")
        val testOne = fileA.child("test_one", suite = false, "tests/test_a.py::test_one")
        val fileB = root.child("test_b.py", suite = true, "tests/test_b.py")
        val group = fileB.child("TestGroup", suite = true, "tests/test_b.py::TestGroup")
        val testTwo = group.child("test_two", suite = false, "tests/test_b.py::TestGroup::test_two")
        val subtest = testTwo.child("[x=1]", suite = false, null)
        val testThree = fileB.child("test_three", suite = false, "tests/test_b.py::test_three")

        assertEquals(listOf("tests/test_a.py", "tests/test_b.py::test_three"), ByRerunTargets.ofSelected(listOf(fileA, testOne, testThree)))
        assertEquals(listOf("tests/test_b.py::TestGroup::test_two", "tests/test_a.py::test_one"), ByRerunTargets.ofSelected(listOf(subtest, testOne)))
        assertEquals(listOf("tests/test_b.py::TestGroup"), ByRerunTargets.ofSelected(listOf(group, testTwo, subtest)))
        assertNull(ByRerunTargets.ofSelected(listOf(root, testOne)))
    }

    @Test
    fun `a test with no location, or another framework's, is not rerun`() {
        assertNull(ByRerunTargets.nodeId(null, null))
        assertNull(ByRerunTargets.nodeId("python<tests>://test_x", null))
        assertNull(ByRerunTargets.nodeId("by_test://", ""))
        // the reporter's import error is a test of the file, which has no node id to run again
        assertNull(ByRerunTargets.nodeId("file:///p/tests/test_broken.by", null))
    }
}
