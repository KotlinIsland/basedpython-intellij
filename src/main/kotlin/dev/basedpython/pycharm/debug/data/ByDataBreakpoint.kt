package dev.basedpython.pycharm.debug.data

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.project.Project
import com.intellij.platform.dap.DapDebugSession
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.breakpoints.XBreakpoint
import com.intellij.xdebugger.breakpoints.XBreakpointHandler
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.jetbrains.dap.protocol.EventType
import com.jetbrains.dap.protocol.FrameId
import dev.basedpython.pycharm.debug.ByBpdProse
import dev.basedpython.pycharm.debug.bool
import dev.basedpython.pycharm.debug.drawBreakpoint
import dev.basedpython.pycharm.debug.int
import dev.basedpython.pycharm.debug.obj
import dev.basedpython.pycharm.debug.objOrNull
import dev.basedpython.pycharm.debug.string
import dev.basedpython.pycharm.util.BasedPythonBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * What a data breakpoint watches: the place bpd named when asked ([dataId]), what it said the place
 * is, and the session it belongs to.
 *
 * A place is bpd's for one session — `place-1` is the first place that session's program was asked
 * about, and means nothing to the next — so a data breakpoint lives as long as its [session], and
 * bpd says so of each one (`canPersist: false`).
 */
class ByDataBreakpointProperties : XBreakpointProperties<ByDataBreakpointProperties>() {
    var dataId: String = ""
    var description: String = ""

    /** The session that asked for it ([ByDataBreakpointHandler.token]). */
    var session: String = ""

    override fun getState(): ByDataBreakpointProperties = this

    override fun loadState(state: ByDataBreakpointProperties) {
        dataId = state.dataId
        description = state.description
        session = state.session
    }
}

/**
 * Stop when a value is written: a data breakpoint, made from a variable in the Variables view
 * ([ByStopWhenWrittenAction]) and listed with the other breakpoints, where its condition and
 * suspend policy are set. Never added from the Breakpoints dialog, since what it watches is a place
 * bpd names in a running program.
 */
internal class ByDataBreakpointType : XBreakpointType<XBreakpoint<ByDataBreakpointProperties>, ByDataBreakpointProperties>(
    ID,
    BasedPythonBundle.message("debug.breakpoint.data.title"),
) {
    override fun createProperties(): ByDataBreakpointProperties = ByDataBreakpointProperties()

    /** bpd's words for the place, as plain text: the Breakpoints dialog draws it so, and a tooltip escapes it. */
    override fun getDisplayText(breakpoint: XBreakpoint<ByDataBreakpointProperties>): String =
        breakpoint.properties?.description?.takeIf { it.isNotBlank() }?.let(ByBpdProse::plain) ?: BasedPythonBundle.message("debug.breakpoint.data.title")

    override fun isAddBreakpointButtonVisible(): Boolean = false

    override fun getEnabledIcon() = AllIcons.Debugger.Db_field_breakpoint

    override fun getDisabledIcon() = AllIcons.Debugger.Db_disabled_field_breakpoint

    companion object {
        const val ID: String = "basedpython-data"
    }
}

/** The data breakpoint type, as the platform registered it. */
internal fun dataBreakpointType(): ByDataBreakpointType? = XDebuggerUtil.getInstance().findBreakpointType(ByDataBreakpointType::class.java)

/**
 * Sends a bpd session's data breakpoints, the whole list on every change as `setDataBreakpoints`
 * asks, and draws bpd's verdict on each.
 *
 * Only the ones this session asked for: another session's place is a place in another program. Each
 * goes when this session does ([removeOwn]), and one a session left behind — the IDE closed while it
 * ran — when the next starts.
 *
 * bpd keeps a breakpoint's id while it is sent again unchanged, and says when the place it watches
 * stops existing (a `breakpoint` event, `changed`, [changed]); a stop names the id it hit
 * ([breakpointOf]).
 */
internal class ByDataBreakpointHandler(
    private val dapSession: DapDebugSession,
    private val session: XDebugSession,
    /** The session's, in which a breakpoint bpd named a place for is made. */
    private val scope: CoroutineScope,
) : XBreakpointHandler<XBreakpoint<ByDataBreakpointProperties>>(ByDataBreakpointType::class.java) {

    /** What marks this session's data breakpoints: [ByDataBreakpointProperties.session]. */
    val token: String = UUID.randomUUID().toString()

    private val lock = Any()

    /** This session's enabled data breakpoints, in the order they were registered. */
    private val wanted = LinkedHashSet<XBreakpoint<ByDataBreakpointProperties>>()

    /** bpd's id for each, from its last answer. */
    private val ids = HashMap<Int, XBreakpoint<ByDataBreakpointProperties>>()

    init {
        LIVE.add(token)
        removeLeftBehind(session.project)
    }

    override fun registerBreakpoint(breakpoint: XBreakpoint<ByDataBreakpointProperties>) {
        if (breakpoint.properties?.session != token) return
        val changed = synchronized(lock) { wanted.add(breakpoint) }
        if (changed) send()
    }

    override fun unregisterBreakpoint(breakpoint: XBreakpoint<ByDataBreakpointProperties>, temporary: Boolean) {
        if (breakpoint.properties?.session != token) return
        val changed = synchronized(lock) { wanted.remove(breakpoint) }
        if (changed) send()
    }

    /**
     * Asks bpd where [target], in [frame], is stored, and makes a data breakpoint on that place; or
     * tells [refused] bpd's reason it cannot be watched — a local, a value an evaluation made,
     * anything that is not a key of a dict.
     */
    fun watch(frame: FrameId, target: ByDataBreakpointRequests.Target, refused: (String) -> Unit) {
        dapSession.post {
            when (val watchable = ByDataBreakpointRequests.info(server, frame, target)) {
                is ByDataBreakpointRequests.Watchable.Place -> add(session.project, watchable.dataId, watchable.description)
                is ByDataBreakpointRequests.Watchable.Refused -> refused(watchable.reason)
                null -> Unit
            }
        }
    }

    private fun add(project: Project, place: String, description: String) {
        scope.launch {
            val type = dataBreakpointType() ?: return@launch
            val properties = ByDataBreakpointProperties().also {
                it.dataId = place
                it.description = description
                it.session = token
            }
            edtWriteAction {
                if (!project.isDisposed && token in LIVE) {
                    XDebuggerManager.getInstance(project).breakpointManager.addBreakpoint(type, properties)
                }
            }
        }
    }

    /** The data breakpoint bpd's id [id] is, as its last answer named it. */
    fun breakpointOf(id: Int): XBreakpoint<ByDataBreakpointProperties>? = synchronized(lock) { ids[id] }

    /** A `breakpoint` event: one about a data breakpoint redraws it, any other is the platform's. */
    fun changed(body: JsonElement) {
        val breakpoint = body.objOrNull()?.obj("breakpoint") ?: return
        val id = breakpoint.int("id") ?: return
        val ours = breakpointOf(id) ?: return
        draw(ours, verified = breakpoint.bool("verified") == true, message = breakpoint.string("message"))
    }

    /** Sends the whole list: DAP replaces the set with each `setDataBreakpoints`. */
    private fun send() {
        dapSession.post {
            val asked = synchronized(lock) { wanted.toList() }
            val verdicts = when (val answer = ByDataBreakpointRequests.set(server, asked.map(::wanted))) {
                is ByDataBreakpointRequests.Set.Verdicts -> answer.verdicts
                is ByDataBreakpointRequests.Set.Refused -> {
                    asked.forEach { session.drawBreakpoint(it, AllIcons.Debugger.Db_invalid_breakpoint, answer.reason) }
                    return@post
                }
                null -> return@post
            }
            synchronized(lock) {
                ids.clear()
                asked.zip(verdicts).forEach { (breakpoint, verdict) -> verdict.id?.let { ids[it] = breakpoint } }
            }
            asked.zip(verdicts).forEach { (breakpoint, verdict) -> draw(breakpoint, verdict.verified, verdict.message) }
        }
    }

    /** A breakpoint bpd is watching with is drawn as it is; one it is not, invalid, with bpd's reason. */
    private fun draw(breakpoint: XBreakpoint<ByDataBreakpointProperties>, verified: Boolean, message: String?) {
        if (verified) {
            session.drawBreakpoint(breakpoint, null, null)
        } else {
            session.drawBreakpoint(breakpoint, AllIcons.Debugger.Db_invalid_breakpoint, message)
        }
    }

    private fun wanted(breakpoint: XBreakpoint<ByDataBreakpointProperties>) = ByDataBreakpointRequests.Wanted(
        dataId = breakpoint.properties?.dataId.orEmpty(),
        condition = breakpoint.conditionExpression?.expression?.takeIf { it.isNotBlank() },
    )

    /** The session has ended: its data breakpoints watch places in a program that is gone. */
    fun removeOwn() {
        LIVE.remove(token)
        remove(session.project) { it == token }
    }

    companion object {
        /** DAP's `breakpoint` event, read whole: [changed] picks out what is a data breakpoint's. */
        val BREAKPOINT_EVENT: EventType<JsonElement> = EventType("breakpoint", JsonElement.serializer())

        /** The tokens of the sessions that are running. */
        private val LIVE: MutableSet<String> = ConcurrentHashMap.newKeySet()

        private fun removeLeftBehind(project: Project) = remove(project) { it !in LIVE }

        private fun remove(project: Project, whose: (String) -> Boolean) {
            val application = ApplicationManager.getApplication() ?: return
            application.invokeLater({
                if (project.isDisposed) return@invokeLater
                val type = dataBreakpointType() ?: return@invokeLater
                val manager = XDebuggerManager.getInstance(project).breakpointManager
                val gone = manager.getBreakpoints(type).filter { whose(it.properties?.session.orEmpty()) }
                if (gone.isNotEmpty()) runWriteAction { gone.forEach(manager::removeBreakpoint) }
            }, ModalityState.nonModal())
        }
    }
}
