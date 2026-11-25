package dev.basedpython.pycharm.run.test.tree

import com.intellij.execution.testframework.sm.ServiceMessageBuilder
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage
import jetbrains.buildServer.messages.serviceMessages.ServiceMessageTypes
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Gives each test and suite a run reports the location URL [ByTestKeys] names it by, in place of the one
 * the run wrote, so the platform keeps its result where the editor looks for it.
 *
 * A run writes one of two locations, and each says which file the test is in:
 *  - `file://<absolute path>:<line>`, from `by`'s reporter: the project's file, the `.by` of a test a
 *    staged run ran as python too, by its path on the machine the run was on — a run target's, which
 *    [fromTarget] makes this machine's.
 *  - `by_test://<node id>`, from this plugin's reading of pytest's `-v` lines and unittest's: the file
 *    pytest named, from its rootdir, which [ByTestSources.sourceFile] places in the project; a file it
 *    cannot place keeps its location, which still opens what it can.
 *
 * And the test's id, its node id after the file, is the `metainfo` the reporter gives a test, the
 * `by_test://` node id, or the `nodeId` of a reporter that gives each node its node id. A class's suite
 * from a reporter that gives none, 0.0.3's, is named by its name inside its file's suite.
 *
 * A test whose node id was only in its location is given it as its `metainfo`, which is where a rerun
 * of failed tests and the node view read it ([dev.basedpython.pycharm.run.test.ByRerunTargets]).
 *
 * Fed every message of the run, after [ByNodeIds] has given it a `nodeId` and `parentNodeId`.
 *
 * @param staged whether the run's node ids name a tree `by run` staged; see [ByTestSources.sourceFile]
 * @param fromTarget the file of the project a run target's path is, for a run on one
 */
internal class ByTestKeyedMessages(
    private val project: Project,
    private val staged: Boolean?,
    private val fromTarget: ((String) -> Path?)?,
) {

    /** A suite's key, taken apart, by its `nodeId`: what a suite or test inside it is named from. */
    private class Keyed(val path: String, val id: String?)

    private val suites = HashMap<String, Keyed>()

    /** Each path the run wrote, as this machine's file, spelled as the project spells it; null when it is none. */
    private val spelled = HashMap<String, String?>()

    /** pytest's rootdir, from the header of a run read from its lines. */
    private var rootdir: String? = null

    /** Says where pytest named the run's files from, as its header's `rootdir:` line did. */
    fun rootdir(reported: String) {
        rootdir = local(reported)
    }

    fun keyed(message: ServiceMessage): ServiceMessage {
        val kind = message.messageName
        if (kind != ServiceMessageTypes.TEST_SUITE_STARTED && kind != ServiceMessageTypes.TEST_STARTED) return message
        val attributes = message.attributes
        val hint = attributes[LOCATION_HINT] ?: return message
        val name = attributes[NAME] ?: return message
        val (path, hintNodeId) = where(hint) ?: return message
        val metainfo = attributes[METAINFO]?.takeIf { it.isNotBlank() }
        val nodeId = attributes[NODE_ID]
        val id = (metainfo ?: hintNodeId ?: nodeId)?.let(ByTestKeys::idOf)
            ?: attributes[PARENT_NODE_ID]?.let(suites::get)?.takeIf { it.path == path }?.let { parent ->
                parent.id?.let { "$it$NAMES$name" } ?: name
            }
        if (kind == ServiceMessageTypes.TEST_SUITE_STARTED && nodeId != null) suites[nodeId] = Keyed(path, id)
        val changes = linkedMapOf(LOCATION_HINT to ByTestKeys.ofPath(project, path, id))
        if (kind == ServiceMessageTypes.TEST_STARTED && metainfo == null && hintNodeId != null) changes[METAINFO] = hintNodeId
        return message.with(changes)
    }

    /** The file [hint] says, as this machine's absolute path, and the node id it carries, if it is one. */
    private fun where(hint: String): Pair<String, String?>? = when {
        hint.startsWith(FILE_PREFIX) -> local(splitPosition(hint.removePrefix(FILE_PREFIX)).first)?.let { it to null }
        hint.startsWith(NODE_ID_PREFIX) -> {
            val nodeId = hint.removePrefix(NODE_ID_PREFIX)
            ByTestSources.sourceFile(project, nodeId, staged, rootdir)?.let { it.path to nodeId }
        }
        else -> null
    }

    /** [reported], a path the run wrote, as this machine's, spelled as the project's directory is. */
    private fun local(reported: String): String? {
        if (reported in spelled) return spelled[reported]
        val here = if (fromTarget == null) reported.replace('\\', '/') else fromTarget(reported)?.invariantSeparatorsPathString
        return here?.let(::projectSpelling).also { spelled[reported] = it }
    }

    /**
     * [path] under the project's directory as the project names that directory. `by` writes a path from
     * the working directory the system gives it, whose links are resolved — `/private/tmp/p` for a
     * project opened as `/tmp/p` — and the editor names a file by the project's own spelling.
     */
    private fun projectSpelling(path: String): String {
        val base = project.basePath?.trimEnd('/') ?: return path
        if (path.startsWith("$base/")) return path
        val real = realPath(path) ?: return path
        val realBase = realPath(base) ?: return path
        if (!real.startsWith(realBase) || real == realBase) return path
        return base + "/" + realBase.relativize(real).invariantSeparatorsPathString
    }

    /** The file at [path] with its links resolved, or null when there is none there. */
    private fun realPath(path: String): Path? {
        val file = LocalFileSystem.getInstance().findFileByPath(path) ?: return null
        return runCatching { file.toNioPath().toRealPath() }.getOrNull()
    }

    private fun ServiceMessage.with(changes: Map<String, String>): ServiceMessage {
        val builder = ServiceMessageBuilder(messageName)
        for ((key, value) in attributes) builder.addAttribute(key, changes[key] ?: value)
        for ((key, value) in changes) if (key !in attributes) builder.addAttribute(key, value)
        return checkNotNull(ServiceMessage.parse(builder.toString())) { "not a service message: $builder" }
    }

    private companion object {
        const val NAME = "name"
        const val NODE_ID = "nodeId"
        const val PARENT_NODE_ID = "parentNodeId"
        const val LOCATION_HINT = "locationHint"
        const val METAINFO = "metainfo"
        const val NAMES = "::"
        const val FILE_PREFIX = "file://"
        const val NODE_ID_PREFIX = ByTestLocator.PROTOCOL + "://"
    }
}
