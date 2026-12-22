package dev.basedpython.pycharm.debug.bpd

/**
 * Every session of [ByBpdLiveSessionTest] again, started as on Windows: with `bpd` as `by run`'s
 * launcher itself ([ByBpdLauncher]) rather than the script. `bpd` is that on every system, so this
 * runs the chain wherever the tests do; what it cannot show is `CreateProcess` starting it.
 *
 * It needs a `bpd` newer than 0.0.1a8. `.github/scripts/test-bundled-toolchain.sh` runs it with the
 * one the plugin bundles.
 */
class ByBpdLauncherLiveSessionTest : ByBpdLiveSessionTest() {
    override val osName: String = "Windows 11"
}
