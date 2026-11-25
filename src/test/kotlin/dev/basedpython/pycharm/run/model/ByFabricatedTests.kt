package dev.basedpython.pycharm.run.model

import com.google.gson.Gson
import dev.basedpython.pycharm.lsp.ext.ByTestItemReply

/**
 * A `by/testItems` answer written by hand, for what no `by` answers yet: the cases of a parametrized
 * test, in the format agreed with `by` ([ByTestItem]). [SOURCE] is a test module, and [ITEMS] what `by`
 * is to say of it: its tests and class, and `test_number`'s two cases, each on its row.
 */
internal object ByFabricatedTests {

    val SOURCE = """
        import pytest


        def test_ok():
            assert True


        class TestGroup:
            def test_in_class(self):
                assert False


        @pytest.mark.parametrize("number", [10, 20])
        def test_number(number):
            assert number == 10

    """.trimIndent()

    private fun range(line: Int, start: Int, endLine: Int, end: Int) =
        """{"start":{"line":$line,"character":$start},"end":{"line":$endLine,"character":$end}}"""

    private val JSON = """
        [{"name":"test_ok","kind":"function","id":"test_ok","unittest":false,"children":[],
          "range":${range(3, 0, 4, 15)},"selectionRange":${range(3, 4, 3, 11)}},
         {"name":"TestGroup","kind":"class","id":"TestGroup","unittest":false,
          "range":${range(7, 0, 9, 20)},"selectionRange":${range(7, 6, 7, 15)},
          "children":[{"name":"test_in_class","kind":"function","id":"TestGroup::test_in_class","unittest":false,"children":[],
                       "range":${range(8, 4, 9, 20)},"selectionRange":${range(8, 8, 8, 21)}}]},
         {"name":"test_number","kind":"function","id":"test_number","unittest":false,
          "range":${range(12, 0, 14, 23)},"selectionRange":${range(13, 4, 13, 15)},
          "children":[
            {"kind":"case","id":"test_number[10]","name":"test_number[10]","unittest":false,"children":[],
             "range":${range(12, 36, 12, 38)},"selectionRange":${range(12, 36, 12, 38)}},
            {"kind":"case","id":"test_number[20]","name":"test_number[20]","unittest":false,"children":[],
             "range":${range(12, 40, 12, 42)},"selectionRange":${range(12, 40, 12, 42)}}]}]
    """.trimIndent()

    val ITEMS: List<ByTestItem> get() = items(JSON)

    fun items(json: String): List<ByTestItem> = Gson().fromJson(json, Array<ByTestItemReply>::class.java).map(ByTestItem::of)
}
