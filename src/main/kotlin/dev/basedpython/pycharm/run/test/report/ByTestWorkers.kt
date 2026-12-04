package dev.basedpython.pycharm.run.test.report

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.openapi.diagnostic.logger

/**
 * The workers pytest-xdist starts, as `by`'s reporter tells of them in its `byWorkers` service message,
 * sent once by the pytest that starts them, after `bySession` and before the first test: `bySession` is
 * sent before pytest-xdist knows how many. None is sent of a run without workers, nor of one whose
 * workers pytest-xdist could not set up. The root's summary shows it beside the session ([ByTestSummaryModel]).
 *
 * @property workers how many workers pytest-xdist starts, as its header's `created: 2/2 workers` counts them
 * @property asked how many `-n` asked for, `-n auto` as the number pytest-xdist made of it; null for a run of
 *   `--tx` alone, which asks for none with `-n`
 */
internal data class ByTestWorkers(val workers: Int, val asked: Int?) {

    companion object {
        private val LOG = logger<ByTestWorkers>()

        /** The service message `by` sends the workers in, as its `data`. */
        const val MESSAGE = "byWorkers"

        /** [data], a `byWorkers`'s json, or null when it is none: logged, as it is a `by` this plugin cannot read. */
        fun parse(data: String): ByTestWorkers? = try {
            read(JsonParser.parseString(data).asJsonObject)
        } catch (e: JsonParseException) {
            LOG.warn("a byWorkers that is not json: $data", e)
            null
        } catch (e: IllegalStateException) {
            LOG.warn("a byWorkers not as by documents it: $data", e)
            null
        } catch (e: UnsupportedOperationException) {
            LOG.warn("a byWorkers not as by documents it: $data", e)
            null
        } catch (e: NumberFormatException) {
            LOG.warn("a byWorkers not as by documents it: $data", e)
            null
        }

        private fun read(json: JsonObject): ByTestWorkers = ByTestWorkers(
            workers = checkNotNull(json.get("workers")?.takeUnless { it.isJsonNull }) { "no workers" }.asInt,
            asked = json.get("asked")?.takeUnless { it.isJsonNull }?.asInt,
        )
    }
}
