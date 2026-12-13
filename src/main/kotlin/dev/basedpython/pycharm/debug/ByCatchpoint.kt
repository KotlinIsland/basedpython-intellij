package dev.basedpython.pycharm.debug

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.fields.IntegerField
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.FormBuilder
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.breakpoints.SuspendPolicy
import com.intellij.xdebugger.breakpoints.XBreakpoint
import com.intellij.xdebugger.breakpoints.XBreakpointHandler
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.intellij.xdebugger.breakpoints.ui.XBreakpointCustomPropertiesPanel
import dev.basedpython.pycharm.util.BasedPythonBundle
import javax.swing.JComponent

/**
 * What a catchpoint catches: an audit event by its name, `socket.connect`, a family of them,
 * `socket.*`, or `*`; and how many to let pass first.
 *
 * Its condition, its log expression and its suspend policy are the breakpoint's own, as every
 * breakpoint's are; bpd evaluates the condition and writes the log against the event, with `event`
 * its name and `args` the tuple it was raised with, and nothing of the frame.
 */
class ByCatchpointProperties : XBreakpointProperties<ByCatchpointProperties>() {
    var event: String = ""

    /** The program raises the event itself, through `sys.audit`, so no table of cpython's holds it. */
    var custom: Boolean = false

    /** bpd's `hits`: `exactly`, `at_least` or `every`; null for every event. */
    var hits: String? = null
    var hitCount: Int = 1

    override fun getState(): ByCatchpointProperties = this

    override fun loadState(state: ByCatchpointProperties) {
        event = state.event
        custom = state.custom
        hits = state.hits
        hitCount = state.hitCount
    }
}

/**
 * Stop when the program does something: a catchpoint, bpd's breakpoint on an audit event — before a
 * file is opened, a process started, a socket connected, an import made — wherever in the program
 * or its libraries it happens. Added with the Breakpoints dialog's *+*.
 *
 * bpd's alone: under debugpy one is drawn invalid and says so.
 */
internal class ByCatchpointType : XBreakpointType<XBreakpoint<ByCatchpointProperties>, ByCatchpointProperties>(
    ID,
    BasedPythonBundle.message("debug.breakpoint.catch.title"),
) {
    override fun createProperties(): ByCatchpointProperties = ByCatchpointProperties()

    override fun getDisplayText(breakpoint: XBreakpoint<ByCatchpointProperties>): String {
        val properties = breakpoint.properties ?: return BasedPythonBundle.message("debug.breakpoint.catch.title")
        return if (properties.custom) BasedPythonBundle.message("debug.breakpoint.catch.custom", properties.event) else properties.event
    }

    override fun isAddBreakpointButtonVisible(): Boolean = true

    override fun addBreakpoint(project: Project, parentComponent: JComponent?): XBreakpoint<ByCatchpointProperties>? {
        val event = Messages.showInputDialog(
            project,
            BasedPythonBundle.message("debug.breakpoint.catch.add.label"),
            BasedPythonBundle.message("debug.breakpoint.catch.add.title"),
            null,
        )?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val properties = ByCatchpointProperties().also { it.event = event }
        return XDebuggerManager.getInstance(project).breakpointManager.addBreakpoint(this, properties)
    }

    override fun createCustomPropertiesPanel(project: Project): XBreakpointCustomPropertiesPanel<XBreakpoint<ByCatchpointProperties>> =
        ByCatchpointPanel()

    companion object {
        const val ID: String = "basedpython-catchpoint"
    }
}

/** The event, whether the program raises it itself, and how many to let pass. */
private class ByCatchpointPanel : XBreakpointCustomPropertiesPanel<XBreakpoint<ByCatchpointProperties>>() {

    private val event = JBTextField()
    private val custom = JBCheckBox(BasedPythonBundle.message("debug.breakpoint.catch.customBox"))
    private val hits = ComboBox(arrayOf(ALL, EXACTLY, AT_LEAST, EVERY)).apply {
        renderer = textListCellRenderer("") { kind ->
            when (kind) {
                EXACTLY -> BasedPythonBundle.message("debug.breakpoint.catch.hits.exactly")
                AT_LEAST -> BasedPythonBundle.message("debug.breakpoint.catch.hits.at_least")
                EVERY -> BasedPythonBundle.message("debug.breakpoint.catch.hits.every")
                else -> BasedPythonBundle.message("debug.breakpoint.catch.hits.all")
            }
        }
    }
    private val count = IntegerField(null, 1, Int.MAX_VALUE)

    init {
        hits.addActionListener { count.isEnabled = hits.selectedItem != ALL }
    }

    override fun getComponent(): JComponent = FormBuilder.createFormBuilder()
        .addLabeledComponent(BasedPythonBundle.message("debug.breakpoint.catch.event"), event)
        .addComponent(custom)
        .addLabeledComponent(BasedPythonBundle.message("debug.breakpoint.catch.hits"), hits)
        .addLabeledComponent(BasedPythonBundle.message("debug.breakpoint.catch.count"), count)
        .panel

    override fun loadFrom(breakpoint: XBreakpoint<ByCatchpointProperties>) {
        val properties = breakpoint.properties ?: return
        event.text = properties.event
        custom.isSelected = properties.custom
        hits.selectedItem = properties.hits ?: ALL
        count.value = properties.hitCount.coerceAtLeast(1)
        count.isEnabled = properties.hits != null
    }

    override fun saveTo(breakpoint: XBreakpoint<ByCatchpointProperties>) {
        val properties = breakpoint.properties ?: return
        event.text.trim().takeIf { it.isNotEmpty() }?.let { properties.event = it }
        properties.custom = custom.isSelected
        properties.hits = (hits.selectedItem as String?)?.takeIf { it != ALL }
        properties.hitCount = count.value
    }

    override fun dispose() {}

    private companion object {
        const val ALL = "all"
        const val EXACTLY = "exactly"
        const val AT_LEAST = "at_least"
        const val EVERY = "every"
    }
}

/**
 * Hands this session's catchpoints to [ByBreakpointChannel], which sends them in the `launch` — so
 * they are armed at the program's entry — and with `bpd/setCatchpoints` once it runs, which is what
 * gives each its verdict.
 */
internal class ByCatchpointHandler(private val channel: ByBreakpointChannel) :
    XBreakpointHandler<XBreakpoint<ByCatchpointProperties>>(ByCatchpointType::class.java) {

    override fun registerBreakpoint(breakpoint: XBreakpoint<ByCatchpointProperties>) {
        channel.setCatchpoint(breakpoint, catchOf(breakpoint))
    }

    override fun unregisterBreakpoint(breakpoint: XBreakpoint<ByCatchpointProperties>, temporary: Boolean) {
        channel.setCatchpoint(breakpoint, null)
    }

    companion object {
        /** bpd's catchpoint for [breakpoint], less the id the channel gives it; null for one with no event. */
        fun catchOf(breakpoint: XBreakpoint<ByCatchpointProperties>): ByBreakpointChannel.Catch? {
            val properties = breakpoint.properties ?: return null
            val event = properties.event.trim().takeIf { it.isNotEmpty() } ?: return null
            return ByBreakpointChannel.Catch(
                event = event,
                custom = properties.custom,
                condition = breakpoint.conditionExpression?.expression?.takeIf { it.isNotBlank() },
                hits = properties.hits?.let { ByBreakpointChannel.Hits(it, properties.hitCount.coerceAtLeast(1)) },
                log = logOf(breakpoint),
                suspend = when (breakpoint.suspendPolicy) {
                    SuspendPolicy.ALL -> "all"
                    SuspendPolicy.THREAD -> "thread"
                    SuspendPolicy.NONE -> "none"
                },
            )
        }

        /**
         * The log expression as bpd's log template, which interpolates `{expression}` as a DAP log
         * message does; null for none, and for one that cannot be interpolated whole (see
         * [adapterLogMessage]).
         */
        private fun logOf(breakpoint: XBreakpoint<*>): String? {
            val expression = breakpoint.logExpressionObject?.expression ?: return null
            if (expression.isBlank() || expression.any { it == '\n' || it == '\r' || it == '{' || it == '}' }) return null
            return "{$expression}"
        }
    }
}
