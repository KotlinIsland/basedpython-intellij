package dev.basedpython.pycharm.run.test.report

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.openapi.diagnostic.logger

/**
 * What `by`'s reporter tells of a pytest session in its `bySession` service message, sent once, right
 * after `enteredTheMatrix` and before the first test: what pytest's header writes of it, as data. The
 * root's summary shows it in place of pytest's header text ([ByTestSummaryModel]).
 *
 * @property python the python that runs pytest: its version and implementation, as `platform` names them, and its executable
 * @property pytest pytest's version
 * @property plugins each plugin of an installed distribution pytest registered, in the order of the header's
 *   `plugins:` line, `by`'s own, `by-pytest`, among them
 * @property rootdir the absolute path of the rootdir pytest found
 * @property configfile the absolute path of the configuration file pytest found or was given, null where it found none
 * @property args the arguments pytest was given on its command line, without `addopts`
 * @property xdist whether pytest-xdist runs the tests in workers
 */
internal data class ByTestSession(
    val python: Python,
    val pytest: String,
    val plugins: List<Plugin>,
    val rootdir: String,
    val configfile: String?,
    val args: List<String>,
    val xdist: Boolean,
) {

    data class Python(val version: String, val implementation: String, val executable: String)

    /** A distribution of plugins: its [name], `pytest-xdist`, and its [version]. */
    data class Plugin(val name: String, val version: String)

    /** The plugins the summary names: each but `by`'s own, which every run `by` reports has. */
    val shownPlugins: List<Plugin> get() = plugins.filter { it.name != BY_PYTEST }

    companion object {
        private val LOG = logger<ByTestSession>()

        /** The service message `by` sends the session in, as its `data`. */
        const val MESSAGE = "bySession"

        /** The distribution of `by`'s own pytest plugin. */
        const val BY_PYTEST = "by-pytest"

        /** [data], a `bySession`'s json, or null when it is none: logged, as it is a `by` this plugin cannot read. */
        fun parse(data: String): ByTestSession? = try {
            read(JsonParser.parseString(data).asJsonObject)
        } catch (e: JsonParseException) {
            LOG.warn("a bySession that is not json: $data", e)
            null
        } catch (e: IllegalStateException) {
            LOG.warn("a bySession not as by documents it: $data", e)
            null
        } catch (e: UnsupportedOperationException) {
            LOG.warn("a bySession not as by documents it: $data", e)
            null
        }

        private fun read(json: JsonObject): ByTestSession {
            val python = json.objectOf("python")
            return ByTestSession(
                python = Python(python.string("version"), python.string("implementation"), python.string("executable")),
                pytest = json.objectOf("pytest").string("version"),
                plugins = json.present("plugins")?.asJsonArray?.map { element ->
                    val plugin = element.asJsonObject
                    Plugin(plugin.string("name"), plugin.string("version"))
                }.orEmpty(),
                rootdir = json.string("rootdir"),
                configfile = json.present("configfile")?.asString,
                args = json.present("args")?.asJsonArray?.map { it.asString }.orEmpty(),
                xdist = json.present("xdist")?.asBoolean == true,
            )
        }

        private fun JsonObject.present(name: String): JsonElement? = get(name)?.takeUnless { it.isJsonNull }

        private fun JsonObject.string(name: String): String = checkNotNull(present(name)) { "no $name" }.asString

        private fun JsonObject.objectOf(name: String): JsonObject = checkNotNull(present(name)) { "no $name" }.asJsonObject
    }
}
