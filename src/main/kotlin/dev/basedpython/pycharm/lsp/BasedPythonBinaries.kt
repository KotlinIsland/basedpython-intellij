package dev.basedpython.pycharm.lsp

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import dev.basedpython.pycharm.env.ByEnvironmentKind
import dev.basedpython.pycharm.env.ByEnvironments
import dev.basedpython.pycharm.env.ByLaunch
import dev.basedpython.pycharm.env.bundled.BundledBinaries
import dev.basedpython.pycharm.settings.BasedPythonSettings
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Resolves the `by` (type-checker LSP) and `buff` (formatter LSP) binaries.
 *
 * `by` is a thin, binary-naming layer over [ByEnvironments], which owns the resolution order, venv
 * activation, and uv support. See [ByEnvironments.resolve] for the order. Its path override comes
 * from [BasedPythonSettings.effectiveByPath], so an IDE-wide default set on the "basedpython
 * Defaults" page applies when the project leaves its own path blank.
 *
 * `buff` is not resolved on its own: it is whatever sits beside the `by` that resolved ([buffBeside]).
 * It is an implementation detail of `by`, installed with it by the same `basedpython` package and
 * to be merged into it, so it has no setting of its own, and a `buff` from anywhere else would be
 * one that does not match the `by` running.
 *
 * Returns `null` when nothing is found — callers must not start a process in that case.
 */
object BasedPythonBinaries {

  const val BIN_BY: String = "by"
  const val BIN_BUFF: String = "buff"

  /**
   * Full launch for `by`: executable, any argument prefix (uv), and the environment to run in.
   *
   * With [searchFrom], the venv walk-up starts there instead of at [contextFile]'s content root, and
   * no lock is taken; see [ByEnvironments.resolve].
   */
  fun launchBy(
    project: Project,
    contextFile: VirtualFile? = null,
    kind: ByEnvironmentKind = ByEnvironmentKind.AUTO,
    searchFrom: Path? = null,
  ): ByLaunch? = ByEnvironments.resolve(
    project, BIN_BY, contextFile, kind, BasedPythonSettings.getInstance(project).effectiveByPath, searchFrom,
  )

  /** Full launch for `buff`: the one beside the `by` [launchBy] finds, or `null` with no `by` or none beside it. */
  fun launchBuff(
    project: Project,
    contextFile: VirtualFile? = null,
    kind: ByEnvironmentKind = ByEnvironmentKind.AUTO,
    searchFrom: Path? = null,
  ): ByLaunch? = launchBy(project, contextFile, kind, searchFrom)?.let(::buffBeside)

  /**
   * The `buff` launch that goes with [by]: the same environment and source, run as `buff`.
   *
   * A uv launch names `by` last in its arguments (`uv run --project <dir> by`), and runs `buff` from
   * the same environment by naming it there instead; uv resolves it when it runs, as it does `by`.
   *
   * Otherwise the executable beside `by`'s, with `by`'s extension (`buff.exe` beside `by.exe`), when
   * that is executable. A `by` reached through a symlink — `~/.local/bin/by`, which `uv tool` and
   * pipx point into the tool's own environment — finds `buff` beside the link, where those
   * installers put one too, or failing that beside what the link points to. The binaries bundled in
   * the plugin are asked for by name instead, which also repairs an executable bit the plugin's zip
   * lost ([BundledBinaries.find]).
   */
  internal fun buffBeside(by: ByLaunch): ByLaunch? {
    if (by.prependArgs.isNotEmpty()) {
      if (by.prependArgs.last() != BIN_BY) return null
      return by.copy(prependArgs = by.prependArgs.dropLast(1) + BIN_BUFF)
    }
    if (by.kind == ByEnvironmentKind.BUNDLED && !by.fromOverride) {
      return BundledBinaries.find(BIN_BUFF)?.let { by.copy(exe = it) }
    }
    val name = if (by.exe.fileName.toString().endsWith(".exe", ignoreCase = true)) "$BIN_BUFF.exe" else BIN_BUFF
    val real = try {
      by.exe.toRealPath()
    } catch (_: IOException) {
      null
    }
    return listOfNotNull(by.exe, real)
      .map { it.resolveSibling(name) }
      .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
      ?.let { by.copy(exe = it) }
  }

  /** True when `by` can be located. For availability checks (banners, inspections, gating). */
  fun isByAvailable(project: Project, contextFile: VirtualFile? = null): Boolean =
    launchBy(project, contextFile) != null

  /** True when `buff` can be located. */
  fun isBuffAvailable(project: Project, contextFile: VirtualFile? = null): Boolean =
    launchBuff(project, contextFile) != null

  /**
   * The `by` executable path — for display and tests only.
   *
   * There is deliberately no "just give me the path" API for callers that execute. The executable
   * alone is not enough to run the toolchain: a uv-backed launch execs `uv` and names `by` in
   * [ByLaunch.prependArgs], so appending arguments to the bare path would invoke a different tool.
   * Anything that starts a process must use [launchBy] and honour the prefix and the environment.
   */
  fun resolveByExe(project: Project, contextFile: VirtualFile? = null): Path? = launchBy(project, contextFile)?.exe

  /** The `buff` executable path. See [resolveByExe] — display and tests only. */
  fun resolveBuffExe(project: Project, contextFile: VirtualFile? = null): Path? =
    launchBuff(project, contextFile)?.exe

  /** Kept as the resolution-order entry point for tests; delegates to [ByEnvironments]. */
  fun searchStartDirs(contentRoot: Path?, projectBase: Path?): List<Path> =
    ByEnvironments.searchStartDirs(contentRoot, projectBase)
}
