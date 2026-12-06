package dev.basedpython.pycharm.testFramework

import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.testFramework.PlatformTestUtil
import java.util.concurrent.CancellationException

/**
 * Updates [this] toolbar and waits until an update has finished. The update is asynchronous, and one
 * started meanwhile, as a panel does when its state changes, cancels it, so a cancelled one is
 * started again rather than failed on (measured: `CancellationException: get` in
 * `PlatformTestUtil.waitForFuture` at a load average of 130). On the EDT.
 */
fun ActionToolbarImpl.updateAndWait() {
    repeat(20) {
        try {
            PlatformTestUtil.waitForFuture(updateActionsAsync())
            return
        } catch (e: AssertionError) {
            if (e.cause !is CancellationException) throw e
        }
    }
    error("every update of the toolbar was cancelled")
}
