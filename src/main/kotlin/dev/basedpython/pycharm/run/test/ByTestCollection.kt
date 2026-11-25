package dev.basedpython.pycharm.run.test

/**
 * Where the project's test tree comes from, Settings' *Collect tests with*: pytest's own collection,
 * which `by` runs, or `by`'s reading of the text. One or the other, never mixed: mixing would drop
 * cases pytest found and add ones it would not (`scratch.pytest.md`, *where the tree comes from*).
 *
 * pytest by default, since its collection is the one a run gets: `python_files`, `testpaths`, plugins
 * and `pytest_generate_tests` decide it, and no reading of the text matches all of them. Collecting
 * imports every test module, though, so the plugin never asks for it in a project that is not trusted.
 */
enum class ByTestCollection(
    /** What `by/testItems` calls it, and what Settings stores. */
    val id: String,
) {
    PYTEST("pytest"),
    STATIC("static"),
    ;

    companion object {
        /** Falls back to [PYTEST] for a value written by another version of the plugin, or none. */
        fun of(id: String?): ByTestCollection = entries.firstOrNull { it.id == id } ?: PYTEST

        /**
         * What a `by/testItems` request says: nothing to a `by` that does not take the field ([takesIt]
         * false), which refuses a request carrying it; [STATIC] while the project is not trusted, since
         * pytest's collection runs the project's code; otherwise what Settings chose.
         */
        fun requested(chosen: ByTestCollection, trusted: Boolean, takesIt: Boolean): ByTestCollection? = when {
            !takesIt -> null
            !trusted -> STATIC
            else -> chosen
        }
    }
}
