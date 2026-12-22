# Source-mapped debugging for `.by`

Implemented. Set a breakpoint in a `.by` file, hit Debug on a `by run` configuration, and the
session stops on that line with frames, variables and stepping all reported against the `.by`
source.

Verified end to end against `by` 0.0.1a9 and debugpy 1.8.21 by driving the same protocol exchange
the plugin performs: breakpoint hit, and every user frame reported as `demo.by` at the right line
(`total` at 8, `main` at 13, `<module>` at 16) with locals intact, while the `_by_runner.py` frames
below stay unmapped as they should.

This replaces a belief recorded for a long time in FEATURES.md §64 and in a comment on
`DebugWithPdbAction`: that source-mapped debugging was **blocked upstream** because the transpiler
kept its line map private. It does not. The map is right there.

## What `by run` already gives us

`by run <module>` transpiles into a temp directory and writes two files next to the output:

- `_by_sourcemap.py` —
  ```python
  SOURCEMAP = {
      "/tmp/.tmpXXXX/demo.py": ("/abs/path/demo.by", [None, 0, 1, 2, 3, ...]),
  }
  ```
  One entry per generated file. The list is indexed by *generated* line (0-based) and holds the
  0-based `.by` line it came from, or `None` for emitted prelude that has no source.
- `_by_runner.py` — installs `sys.excepthook`, walks the map, and rewrites tracebacks to `.by`
  paths and lines. This is why an exception under `by run` already reports `.by` frames.

It then runs `<python> _by_runner.py <module> <args...>` with the temp directory as the working
directory and as `sys.path[0]`. Which interpreter is used comes from the `PYTHON` environment
variable, defaulting to `python3` on `PATH`. `PYTHONPATH` is inherited, not cleared.

The mapping is emphatically **not** a constant offset — `by` prepends a prelude whose size depends
on which features the file uses (lazy imports, `dataclass`, checked casts), and a single `.by`
line can become several generated lines (`data class Point:` becomes `@dataclass(slots=True)` plus
`class Point:`). Any design that assumes line-preserving output is wrong.

## Why the obvious approaches fail

**Directory-level path mapping** (debugpy's `pathMappings`, `localRoot`/`remoteRoot`) maps
directories, not lines. Breakpoints would land on the wrong lines.

**Translating in the IntelliJ DAP client.** The platform ships a DAP client
(`intellij.platform.dap`) with `DebugAdapterSupportProvider`, `DebugAdapterDescriptor`,
`DapProcessStarter`. But the outbound breakpoint path runs through `DapBreakpointManager`, which
builds requests from `SourcePosition(VirtualFile, TextPosition)` with no hook to rewrite the source
path or the line before it goes on the wire. `DapVirtualFileResolver.resolve(String): VirtualFile`
covers only the inbound direction — DAP path to file — and says nothing about lines. So the IDE
side can map *frames* back to `.by`, but it cannot map *breakpoints* forward to the generated `.py`.

## How it works

pydevd does the translation. debugpy vendors pydevd, which has first-class support for debugging
generated code — it is how notebook cell debugging works — behind its `set_source_mapping` API (the
same call its `setPydevdSourceMap` DAP request makes). Once a map is registered for a `.by` file,
breakpoints set on that file are placed on the corresponding generated lines, and frames come back
reported against the `.by` file. Both directions, in the debuggee, where the map already lives —
and the bootstrap registers it there, in-process, so the IDE never sends it.

The pieces, all under `src/main/kotlin/dev/basedpython/pycharm/debug/` unless noted:

1. **`ByDapLaunchArgumentsProvider`** declares `by run` configurations debuggable — and *only*
   under the Debug executor, because `DapProgramRunner.canRun` would otherwise route ordinary runs
   through the debug adapter too. It is the first hook in a DAP start, so it also allocates the
   session's port and temp directory (`ByDebugSetup`) and hands them onward through the
   `ByDebugSetups` project service, which deletes the directory when the program ends. The DAP request is `attach`, not `launch`: the IDE starts `by run` exactly as a
   normal run would and connects to the port the debuggee opens.
2. **`ByDebugAdapterDescriptor.configureProfileState`** puts `BASEDPYTHON_DEBUG_PORT`,
   `BASEDPYTHON_DEBUG_INFO_OUT` and the bootstrap directory on `PYTHONPATH` — the platform's hook
   for "this process needs extra parameters before a debugger can connect", and the only moment the
   environment of a process `by` launches can still be changed. `ByCommandLineState` grew
   `infrastructureEnv` and `pythonPathPrefix` for this; the latter *prepends*, so a project that
   sets `PYTHONPATH` itself keeps working.
3. **`resources/debug/sitecustomize.py`** is the bootstrap. `PYTHONPATH` plus a `sitecustomize.py`
   is the one hook that reaches an interpreter you did not launch. It reads `_by_sourcemap.py`,
   calls `debugpy.listen()`, inverts the map and registers every file's with pydevd in-process,
   writes the outcome as JSON, then blocks in `debugpy.wait_for_client()`.
4. **`ByDebugAdapterDescriptor.launchDebugAdapter`** waits for that JSON file and opens the socket.

`ByLineBreakpointType` supplies the `.by` line breakpoints (the Python plugin's is unavailable —
see FEATURES.md §5), and the run configuration's own console and process handler are put back —
the console by the descriptor's `DapExecutionUiSupport`, the handler by `ByDapXDebugProcess` —
since `DapXDebugProcess` otherwise builds a console over the adapter's process and `by run`'s
output — the transpile step included — never travels over DAP.

## The four things that are easy to get wrong

**Nothing may race the platform's configuration.** The platform answers `initialized` by sending
`setBreakpoints` for every file and then `configurationDone`, and `configurationDone` is what lets
the program run. Nothing in its API sits between `initialized` and those requests, and nothing
promises when a request of the plugin's goes out against them — 263.5701 removed the traffic
observer the plugin once used to get its source maps written first, and the protocol handlers that
remain run after the platform's own. So nothing a session needs before the program runs a line is
sent as a request of its own:

- **the maps** under debugpy are registered by the bootstrap inside the debuggee, before it writes
  the report the IDE waits for, so before anything can connect. Under bpd nobody sends them: bpd
  reads `_by_sourcemap.py` itself at `launch`, out of the directory beside the program, and answers
  a `.by` breakpoint that arrives before it `pending` rather than refusing it — then binds it, with
  a `breakpoint` event, once the map is read and the module imported. bpd's wire tests
  `a_by_breakpoint_set_before_the_launch_binds_through_the_map_and_hits` and
  `a_by_breakpoint_in_a_module_the_runner_imports_is_held_until_the_import_binds_it` pin that, and
  `ByBpdLiveSessionTest` drives it from this plugin's side with real `by` and `bpd`
- **what the plugin reads** of bpd's events and **the recomposition watch** ride the `launch`
  itself, as `understands` and `watchRecompositions`: the one request that cannot reach bpd after
  the program has started, because it is what starts it

**Inverting the map.** The forward table is a total function from generated lines to `.by` lines;
the inverse is a relation, because one `.by` line routinely becomes several generated ones. Each
`.by` line is pinned to the **last** generated line that claims it, and consecutive `.by` lines
whose pinned lines are also consecutive coalesce into one run.

Last, not first, and that is not a detail. The extra lines are overwhelmingly *prologue* — setup
emitted ahead of what the user wrote, attributed to the same source line. `def f(a = [])` becomes

```
def f(a = _MISSING):       # .by 1
    if a is _MISSING:      # .by 2
        a = []             # .by 2
    a.append(1)            # .by 2
```

Pinning `.by` 2 to the first of its three lines stopped the debugger on the guard, where `a` is
still the sentinel and the variables view reads `<object object at 0x…>` — the source says `[]`.
Pinning to the last stops on `a.append(1)` with `a == []`. The trade is that a line expanding to
real work *followed* by emitted code (a runtime soundness check after an assignment) now breaks
after the assignment rather than before it: a moment later than ideal, which beats showing an
internal sentinel where a variable should be. The bootstrap's `_invert_lines`, which
`ByDebugBootstrapLinesTest` runs under a real interpreter against this exact transpiler output.

**Reading the debuggee's state.** `sys.argv[0]` *is* available inside `sitecustomize` —
`_PySys_UpdateConfig` runs before `init_import_site` — so the bootstrap can tell the transpiled
program apart from the `python -c` version probe `by` also runs, which must not try to bind a port.
`sys.path[0]` is **not** yet the script's directory at that point, though; CPython computes it
after initialisation. So `_by_sourcemap.py` is loaded by explicit path, not by `import`.

**Resolving the generated path.** `SOURCEMAP`'s keys are not the filenames Python reports in
frames. On macOS the temp directory is reached through `/var` -> `/private/var`; `by` records the
unresolved form and the interpreter reports the resolved one. pydevd matches `runtimeSource`
against a frame's filename with no normalisation of its own, so the first live run produced
breakpoints that reported `"verified": true` and then never hit. The bootstrap calls
`os.path.realpath` before reporting, which is exactly what `by run`'s own `_by_runner.py` does, and
for the same stated reason.

## Failure reporting

The JSON file is the readiness signal *and* the error channel. Waiting on it rather than on the
port is what lets a failure be reported instead of merely timing out: `by run` transpiles the whole
project before the interpreter starts, which can outlast any reasonable connect-retry budget, and
an interpreter with no `debugpy` never opens a port at all. A debuggee that cannot import `debugpy`
writes an error naming its own `sys.executable`, and the IDE turns that into a notification with
an **Install debugpy** action on it. The command behind that action is chosen on the IDE side, not
in the bootstrap: a uv-managed project gets `uv add --dev debugpy`, because a bare `pip install`
there lands in an environment the next sync rebuilds from the lock file and the package silently
disappears again; everything else gets `<interpreter> -m pip install debugpy`, aimed at the exact
executable that reported the failure.

Reporting it this way rather than by throwing is deliberate. The platform reports a failed adapter
launch itself, but only as "failed to launch" with the adapter's name — the sentence the exception
carried stays in the log — and it stops quietly on a
`CantRunException.CustomProcessedCantRunException`, its word for "already reported". So the
notification is raised here and the throw is the silenced kind. A bpd connection that fails while
the session is waiting for it (the record never completes, the socket will not open) is reported the
same way. An adapter that
*refuses* the start request is different, and needs nothing from the plugin: the platform shows the
adapter's own sentence from the error response, beside "Failed to launch program" — measured with a
bpd carrying no agent build. The debuggee is killed on the way out, too: the bootstrap fails at interpreter
startup, before the program body runs, so otherwise pressing Debug would hit no breakpoints and
still run the program to completion with all its side effects.

Which interpreter that is deserves care. `by run` uses `PYTHON`, or else `python3` from `PATH` —
**not** the project `.venv` by construction. But every `by` launch from this plugin goes out with
venv activation applied (`ByCommandLineState.activationEnv` puts `<venv>/bin` at the front of
`PATH`), so in practice `python3` resolves to the project's own interpreter: confirmed live, a run
under activation reports `sys.executable` as `<venv>/bin/python3`. So `uv add --dev debugpy` is the
right answer for a normal project, and the error message names the actual interpreter for every
other case.

A `by` too old to emit `_by_sourcemap.py` still debugs, with a warning notification that
breakpoints in `.by` files will not bind.

The most confusing failure this reporting has had to name so far was not a debugger fault at all.
Two `.by` files whose module paths coincide — `main.by` beside `src/main.by` — are transpiled to
the *same* generated file, and the second write wins. The first source's code never runs and no
breakpoint in it can bind; when the survivor happens to be empty, the program starts, prints
nothing and exits, which looks exactly like a broken debugger. `SOURCEMAP` cannot show it once
loaded, because it is a dict literal whose duplicate key has already collapsed to the last entry —
the bootstrap re-reads the file as a syntax tree, where both keys are still there, and the IDE
names the colliding sources and which one actually runs.

Nothing in the bootstrap may take the user's program down with it: every step runs under a broad
`except`, and a bootstrap that fails means running without a debugger attached.

## Plain `.py` files in a basedpython project

A project is rarely all `.by`. Breakpoints work in its `.py` files too, and the interesting part is
how little it takes: **a `.py` breakpoint needs no source map at all.** `by run` transpiles `.by`
and copies nothing else, so a `.py` module is loaded by the interpreter from where the user wrote
it — the file the breakpoint names *is* the file that runs, at the line it says. Both backends place
it without being told anything: pydevd because it is simply not a file a source map was
registered for, bpd because its mapping layer sends everything that is not `.by` through to its
agent untouched. Verified live against debugpy 1.8.21 with a mixed project: `helper.py:2` reports
`verified`, stops with `a`/`b` bound, and the frames below it are still `main.by:4` and `main.by:7`.

Two things did have to change.

**Who may hold a breakpoint.** `ByLineBreakpointType.canPutAt` accepted `.by` and nothing else, so
the gutter in a `.py` file did nothing at all — in an IDE with no Python plugin there was no other
line breakpoint type to fall back on, and in PyCharm the Python plugin's type is one this session
would never see: `XDebugSessionImpl` dispatches a breakpoint to a handler by **exact type class**,
never by assignability, and `DapBreakpointsDescription` names exactly one. So the type has to claim
`.py` itself. It claims it exactly when this plugin owns the file type — see `ByBreakpointFiles`,
which asks the registry rather than re-deriving the answer from the project markers and the
*Settings | basedpython* ownership choice. That is also what keeps PyCharm quiet: the platform
collects *every* type whose `canPutAt` says yes and puts a "choose a type" popup in front of the
user when more than one does, and here at most one ever can — `PyLineBreakpointType.canPutAt` asks
whether the file is of `PythonFileType`, which is precisely what the file-type overrider changes.
The same predicate now gates the log point gutter gap and `Ctrl+Alt+F8`, so a log point goes where a
breakpoint goes.

**Making the module reachable.** `by run` starts `<python> _by_runner.py` in its temp directory, so
`sys.path[0]` is the transpiled tree and the project directory is on the path nowhere. A project
mixing `helper.py` with `main.by` died on `ImportError: No module named 'helper'` before a debugger
was ever involved — while `by` itself resolved that same import happily when type checking, so the
editor said the code was fine and the run said it was not. `ByCommandLineState` now puts the run's
working directory on `PYTHONPATH`, which is what `python main.py` would have given the program
anyway. It goes *behind* the debugger's bootstrap directory (which must stay first — prepending a
directory prepends its `sitecustomize.py`, and `site` imports exactly one; the bootstrap runs the one
it displaced, the next on `sys.path` *after* its own directory — in a child of a run in place, whose
`PYTHONPATH` starts with the run directory's `boot/`, the first other one is `boot`'s, which ran first
and handed over to the bootstrap, so taking it, as the bootstrap once did, meant the environment's own
never ran), and the transpiled tree
is still `sys.path[0]`, so a generated module continues to win over a stale `.py` of the same name
lying beside the source it came from. Only `by run` and test configurations get it: `by build` and
`by check` start no interpreter, and `PYTHONPATH` is a variable `by` itself reads.

This replaces a limit recorded here and in FEATURES.md §64 — that `.py` files were out of scope and
"fixing it means changing `by run`". The import failure was real; the conclusion drawn from it was
not.

## Known limits

- **Frame lines drift by one at a run boundary.** pydevd's
  `SourceMappingEntry.contains_runtime_line` computes its upper bound as
  `runtime_line + line + end_line` rather than `runtime_line + (end_line - line)`, so every entry
  claims a wider range of generated lines than it owns, and `map_to_client` returns the first entry
  that claims one. Inside a run this is harmless — the entry is linear with slope 1, so a too-wide
  range still yields the right answer. Replaying the real map through the real
  `pydevd_source_mapping` puts the damage at 2 of 17 mapped lines for the sample file, both of them
  the continuation lines of the one expanded statement, each reported exactly one `.by` line late.
  **Breakpoints are unaffected — 0 of 17 misplaced:** that direction bisects on `contains_line`,
  which is correct. Note that some of this is inherent rather than a pydevd bug: a
  `SourceMappingEntry` can only express a bijective run, and `data class Point:` becoming two
  generated lines is not bijective, so no set of entries gets both directions exactly right.
- **Only `by run` and test configurations.** A test run *is* a `by run` — the configuration
  invokes `by run pytest -v` — so the same bootstrap reaches the same interpreter and the same
  maps describe the same transpiled tree; verified live, with a breakpoint in a `.by` test
  stopping and reporting its frame against the source. `by build` and `by check` produce no
  running program to attach to.
- **Exception breakpoints have no "ignore library code" option.** pydevd spells it as a
  `:ignoreLibraries` suffix on the filter id, and with it the breakpoint never fires: the
  transpiled program lives in a temp directory pydevd does not count as project code, and setting
  `IDE_PROJECT_ROOTS` to that directory does not change the verdict. Both filters are offered
  without it. This does mean **On raise** stops on exceptions the program catches deliberately,
  which is why it is off by default. Under **bpd** the session's `justMyCode` is the library choice
  for every exception stop — a library's raise stops where it reaches the program's code — and it
  is the basedpython checkbox under *Debugger | Stepping*, on by default. PyCharm's own *Do not
  step into library scripts* is not read: `PyDebuggerSettings` is internal API.
- **Local only.** The bootstrap resolves paths on the machine that runs the interpreter.
- **Paths have to agree.** A breakpoint's file comes from `VirtualFile.path`; the map's comes from
  `_by_sourcemap.py`. pydevd matches them after `normcase` and `absolute_path`, which is not
  `realpath` — so if the two ever disagreed (a symlinked project root, say), breakpoints would stay
  unverified rather than bind to the wrong place. `by` records absolute source paths, so this has
  not been observed; it is the first thing to check if breakpoints silently do not bind.

## The other debugger in this ecosystem, and the switch to it

`bpd` ([basedpythondebugger](https://github.com/KotlinIsland/basedpythondebugger)) is a Python
debugger built on PEP 669. **This plugin can now drive it, and it is the default** — the setting is
*Settings | basedpython | Debugger*, and debugpy stays reachable there.

The agreement between the two plugins is
[bpd and the basedpython pycharm plugin](https://github.com/KotlinIsland/basedpythondebugger/blob/main/docs/development/basedpython-intellij.md),
which said the switch was this plugin's to make. It has been made.

**Why bpd is the default.** It is PEP 669 native — a line with no breakpoint on it is `DISABLE`d
the first time it is seen. It reports `.by` locations through the source map itself, in its agent,
where a location is *made*, rather than through pydevd's generated-code support. It verifies the
digest of both artefacts before mapping anything, where the debugpy path maps a line whether or
not the pair still matches. And it is the only backend that answers `bpd/facts`, which the
data-flow analysis is seeded from.

### The two backends are not the same shape

| | debugpy | bpd |
| --- | --- | --- |
| Where the adapter lives | inside the debuggee, via `debugpy.listen()` | its own process, started by the wrapper |
| The DAP start request | `Attach`, with a `connect` block | `Launch` |
| How the IDE reaches it | `PYTHONPATH` + `sitecustomize.py` | `PYTHON` + a wrapper script |
| Who maps `.by` lines | pydevd, handed the map in-process by the bootstrap | bpd's own agent |

### Why bpd needs a wrapper

`by run` transpiles into a temp directory, writes `_by_sourcemap.py` beside the generated Python,
runs `<python> _by_runner.py <module>`, and deletes the tree when the program ends. The map lives
exactly as long as the program does. So bpd cannot be handed the program from outside — it has to
*be* the process `by run` starts, which is what bpd's own source-mapping page concluded.

`by run --launcher <wrapper>` is how it gets there. `by run` discovers the interpreter exactly as it
does for a plain run, probes its version itself, and starts `<wrapper> <python> _by_runner.py
<module> <args…>` once, for the program. The wrapper records the interpreter, the directory it was
started in and the arguments, then starts `bpd dap --listen`; the IDE reads the record and sends it
back as the `launch` request. The IDE never names an interpreter: it used to put the wrapper in
`--python`'s place, which switched `by run`'s discovery off and left the IDE guessing which
interpreter the run would have used.

The program it names is `_by_runner.py`, and the launch does not say `"launcher": true`. bpd treats
a launcher's frames as how the program was started — off every stack, never stepped into, and an
uncaught exception stopped in the program's outermost frame — and since `by` f566374c the build's
map names the runner as `LAUNCHER`, which bpd reads itself. Only the latest `by` is supported, so
the field would say again what the map already does; measured against `by` caabe9cac, the stacks
are the same with it and without it.

The wrapper stays in the directory `by run` started it in, which bpd inherits and starts the program
in: the directory the user ran it from, as with no debugger. It used to `cd` to the runner first,
which made the program's working directory the staged tree, and for a run in place the run directory
in `by`'s cache — measured with real `by` and bpd, `os.getcwd()` printed
`~/.cache/ty/basedpython-run/<project>/runs/<digest>`, and a child started as `python child.py` was
not found there. The runner is named by its absolute path; its directory, where the map is, is read
off that path (`ByBpdRecord.runnerDirectoryOf`), not off the working directory.

What the wrapper `exec`s is `bpd dap --listen` with `by run`'s standard input, which is what the
run console writes typed lines to, so the launch says `inheritStdin` and `input()` reads the
console.

Which `bpd`: the one beside the `by` the run starts, else the one beside the interpreter `by run`
chose (a uv project's `.venv/bin`), else the one bundled with the plugin, else the one on `PATH`.
The second is only knowable once `by run` has chosen, so the wrapper applies the order; with none
at all it records that and exits before the program starts, and the session reports it, naming
`basedpython-debugger` as the package to add.

The bundled one used to be taken only beside a bundled `by`, so a project whose `.venv` had `by`
but not `basedpython-debugger` could not debug at all, though the plugin ships a `bpd`. Bundled
comes before `PATH` because that is the order `by` itself is resolved in. Nothing keeps a fallback
`bpd` in step with the project's `by` — one on `PATH` never was — and bpd refuses a source map it
cannot read by naming the `by` that wrote it, which says what to install.

The record is lines rather than JSON: quoting a path into JSON from `sh` needs `sed` and gets a
backslash subtly wrong, and a line needs no quoting at all. bpd's own announcement — where it bound
and the token to present — is appended below it, so one file carries everything.

**On Windows `bpd.exe` is the launcher itself.** `by run` starts its launcher with `CreateProcess`,
which runs an executable rather than honouring a shebang, so a shell script cannot be one there, and
`--launcher` takes a path with no arguments beside it. So the plugin names a `bpd` and says what it is
to do in `BPD_AS_LAUNCHER` (`ByBpdLauncher`): the same record, whose first lines are then one line of
JSON, and the same order for which `bpd` serves the session. bpd keeps the variable from the program.
It needs a bpd newer than 0.0.1a8, and one from before says so by not starting. The `bpd` named is the
bundled one, else the one on `PATH`, else the one beside `by`; an IDE that finds none of them has
nothing to name, and a `bpd` only in the project's environment is not enough by itself.

A program's children are not debugged there: bpd has no way to take one up on Windows and refuses a
launch that asks, so *Debug child processes* is sent as off.

## What bpd tells us that DAP has no field for

A jump — and therefore a frame restart — produces two facts that no `stopped` event has a place for:
the locals cpython bound to `None` on the way, and the breakpoints on the destination line that will
not fire for this pass. bpd used to have nowhere to put them but the console, which a person can read
and a client cannot.

DAP was never the obstacle. Its event bodies are open JSON objects and an adapter may name its own
events; what drops the extras is a client that deserialises into fixed types. The platform's client
dispatches any event name a handler registers (`DapCustomization.registerProtocolHandlers`, with an
`EventType` naming the event and the serializer for its body), and `bpdEvents` registers bpd's with
`JsonElement` as that serializer — so nothing an adapter sends is lost, and a body from a newer bpd
that does not read costs the report rather than an IDE error. `ByRecompositionsWireTest` drives an
event through the platform's own client to the reader.

bpd sends `bpd/moved` carrying its `Jumped` whole; [ByMoved] reads it. And because narrating the same
facts *and* sending them would show everything twice, a client says what it reads — this plugin in
its `launch`, as `understands`; any client with `bpd/understands {"events": [...]}` — and bpd stops
narrating those. A client that says nothing keeps the prose, which is what makes this an addition rather than a migration: measured
both ways against one session, the unaware client still gets
`stop 2: ["later"] held nothing before the move and hold \`None\` now`, and the aware one gets
`"bound_to_none": ["later"]` and no console line at all.

## Data flow: what a stopped program settles about the code below it

On by default; the switch is beside the backend one. While the program is stopped, the branches
below the stop line are answered as the definite `true` or `false` they will be, and code that will
not run is greyed.

It is not a second analysis. `by` reads the same file under a program that pins some names to what
the debugger observed, and its existing reachability machinery then evaluates to something definite
where it would otherwise say "could go either way".

**Only bpd can seed it**, and the reason is the interesting part. A fact is worth carrying to code
that has not run only if it is still true when that code runs — and that judgement can only be made
by something holding the object: whether its type is a heap type (so `__class__` could be
reassigned), whether instances keep a dictionary, whether a length can change. A DAP `variables`
reply carries none of it. So a debugpy session draws nothing rather than drawing something built on
a guess.

The facts that do not survive the trip are dropped here rather than sent: a container's length is
true now and false after the next `append`. A reading that lasts until `__class__` is reassigned
*is* sent, because a type checker already assumes nobody does that, and being stricter than the
checker this feeds would be incoherent rather than safe.

**What it will not tell you.** A condition it cannot decide gets nothing at all — an ambiguous
verdict is what an unseeded reading says about nearly every condition, and a mark on each would be
a screen full of hints that say nothing. A name bound by a loop around the stop line is never
seeded, because the back edge rebinds it: what was observed is true for this iteration and false
for the next.

## Why did this rerender: what bpd knows about a compose runtime

On by default; the switch is beside the data-flow one. A basedpython-ui program keeps a bounded
record of why every scope ran, what every state write did and what every frame cost
(`basedpython_ui.runtime.Trace`, the layout in basedpython-ui's `docs/development/trace-protocol.md`),
and bpd reads it: `bpd/recompositions` at a stop answers with the ring as it stands, and
`bpd/watchRecompositions {on}` makes bpd forward every record as it is made, as a `bpd/recomposition`
event. Every location in a record has already been through the build's source map, so what arrives
is `.by` files and lines with the generated place beside each.

The plugin shows it in two places. The **basedpython Recompositions** tool window is the record,
frame by frame: each run with its origin (`first`, `self`, `parent`), its cost and its key, and under
it every reason the runtime wrote down, as a sentence — `count 0 → 2, set at counter.by:14` for a
state write, with `posted from thread N` when it came from another thread and `nothing depends on it`
when no tracker was notified; `step 1 → 2` or `step: a Draft is unstable, never compared` for an
argument; `total 1 → 2 because …` for a derived; and created, inline, invalidated, uncommitted,
recovery and dirty as themselves. There is no key cause: a key change is `created` on the new scope,
and the old key is named under the parent's `disposed` once the parent's run has ended and the
runtime knows the key was really given up. A write that made nothing run is listed under its frame,
because that is the write worth seeing and it appears nowhere else; a write that made something run
is that run's cause and is not listed twice — judged within its own frame, since the protocol
promises the two share one, so a write in the current frame whose run has not happened yet (a stop
in the middle of a handler) shows. Errors and refused writes are rows, marked. Double-click, or
*Jump to Source*, opens the write site of a state cause and the definition of a run's composable;
*Jump to Call Site* opens where the parent called it. Both open the `.by` place; the generated one is
in the row's tooltip and nowhere else, since the transpiled tree lives in a temp directory nobody
edits. Where the map could not put a `.by` line in front of a generated one it says why, and the
tooltip carries that as a clause — `the transpiler emitted this line and no line of counter.by is
behind it`. That reason is bpd's `Unmapped`, an internally tagged enum, so it arrives as an object
(`{"unmapped": "no_source_line", …}`) and is read by its tag; the type is `#[non_exhaustive]`, so a
tag from a newer bpd is written out as itself rather than dressed up as one of these — and, unlike
an unknown record or cause, it never costs the location it is about, which is still exactly the
place it was. *Watch* toggles the stream, *Refresh* reads the ring again while stopped, *Clear*
forgets what is shown, and typing is a speed search — it jumps to and highlights the rows whose
sentence contains the text, and hides nothing.

The second place is the editor: while the program is stopped, the definition line of every
composable that ran in the latest frame carries `ran ×N · <the first reason>` in the margin past the
end of the line — painted, not inlaid, the way the data-flow verdicts are, so nothing reflows — and
the labels go when the program resumes. The records stay: the question is usually asked at a later
stop than the one where the thing happened, so they are kept for the session and forgotten when it
ends. A pull at a stop is merged into what a watch has already appended rather than added to it, so
nothing is listed twice: the pull is the truth for every frame it carries, and what the watch held
survives only in frames older than the pull's oldest — records that have fallen off the ring since.
The window keeps at most 8192 records (twice the ring, twice what a pull can carry); past that the
oldest are let go and a row at the bottom says how many.

**It is bpd's alone, decided from the backend**, as hot reload is: the requests are bpd's own and DAP
has no capability flag for a custom request, so a debugpy session is asked nothing. And it is
**refused in a sentence**, not with an error, for the ordinary case — a program that has not
imported `basedpython_ui.runtime`, or runs it with `trace=False`, or writes a trace format this bpd
does not read. The sentence is what the window shows instead of rows, and it is logged once per
session at debug level. Every body is read field by field, total over any json: a record or a cause
a newer bpd has grown costs that record, never the session, and the count of what could not be read
is a row at the bottom of the tree rather than a silence. `bpd/recomposition` is named in the
launch's `understands`, so bpd does not narrate each run on the console as well.

A watch that was on before the session began sees the first frame: it is asked for in the `launch`
itself, as `watchRecompositions`, and bpd turns it on before the program runs a line — the launch
cannot reach bpd after the program has started, because it is what starts it, so this depends on no
order of the platform's requests. bpd accepts a watch before the program has imported the runtime,
watching being an interest in records to come. Should bpd refuse it anyway, the watch
is sent again at the first stop and after every pull for as long as the preference is on and bpd
has not confirmed; a refusal of the watch is never the window's state — it is said once, as a
notification and in the toggle's description, and the toggle shows what bpd last confirmed. The
stream never blocks the program: bpd drops a record it cannot hand on at once and counts it, and
the count arrives on the next record as `dropped_before`, which the window keeps as a row at the
place it happened (`3 records were dropped before this one because the program outran the
debugger`) and counts into the total at the bottom. Events are put on screen at most every 100 ms,
and a burst touches only the frames it changed. A pull that gets no answer — bpd did not answer
within 2 s, or the request failed for a reason that is not a refusal — is its own sentence in the
window, never "nothing has run".

## Two things the console taught us

**The adapter must not inherit the console.** `debugpy.listen()` spawns the debug adapter as a
subprocess that deliberately outlives the debuggee, and a subprocess inherits descriptors 1 and 2.
The IDE decides a run has finished when the process's stdout reaches EOF, and the adapter holds
that pipe for the life of the session — so the program printed its output, exited, and the run sat
there looking hung until somebody pressed Stop. It reproduces only with a pipe *and* a connected
client, which is why redirecting to a file never showed it. The bootstrap points 1 and 2 at
`os.devnull` across the spawn and restores them immediately; the adapter talks over sockets, so it
loses nothing.

**Whether the adapter's `output` events are our output depends on the backend, and getting that
wrong deletes the program's entire output.** `DapXDebugProcess` forwards every one to the console,
which is right when the adapter owns the debuggee. Under **debugpy** it does not: the console is
already attached to the real `by run` process, which the interpreter is a child of, so those events
are at best a second copy — and debugpy opens each session with two bare ones reading `ptvsd` and
`debugpy`, which landed in front of the program's first line. They are dropped.

Under **bpd** the opposite holds. bpd starts the interpreter itself and captures its streams, and
the wrapper points `bpd dap`'s own stdout at the record file, so nothing the program prints reaches
the process the IDE started. Dropping these was dropping everything: `print` went nowhere at all.
The two channels are disjoint, and measured so — a `by run` session whose program printed
`total=3` and whose source drew a `redundant-return-annotation` warning put the warning on the
process's stdout and the program's line in a single `('stdout', 'total=3\n')` event, neither on the
other's channel. So forwarding adds the program's output without doubling the diagnostics.

`ByDebugBackend.ownsDebuggeeOutput` is the switch, on the enum rather than derived from
`DapStartRequest.Launch` — which today picks out the same backend, but attaching and owning the
debuggee's streams are two facts, and a third backend that split them would silently get the wrong
answer from the proxy.

**And the category means what DAP says it means.** The platform's mapping is `console` → system,
`stderr` → error, everything else → stdout, which is wrong in both directions once these events are
being printed. `telemetry` is data for the client rather than text for a person, and printing it
puts adapter bookkeeping in the middle of the program's output. `important` is defined as what a
user should see *even with the console collapsed*, and bpd reserves it for exactly that — a blind
spot in subprocess tracking, a refused code replacement, a reminder that recording is on and
costing four times a bare run. Filed as ordinary stdout each of those scrolls past under the
program's own output. `ByAdapterOutput` maps them: `stdout` ordinary, `console` and an omitted
category system (DAP's own default), `stderr` and `important` prominent, `telemetry` nowhere, and
an unrecognised category shown rather than dropped — an adapter may invent one, and silence is the
only outcome nothing later can recover from.

## What a breakpoint's hit holds

A line breakpoint's *Suspend* — *All*, *Thread* or none — has no field in DAP's `SourceBreakpoint`,
and the platform sends `setBreakpoints` itself, again whenever a file's set changes, with fresh ids.
Under bpd it goes beside it, by the file and line both requests name: `suspendPolicies` in the
`launch`, and `bpd/setSuspendPolicies` with the whole set once the launch is answered and on every
change (`ByBreakpointChannel`). bpd holds `all` as it holds a stop-the-world stop, `thread` as it
holds any other, and `none` not at all — the hit is counted and its log message written. So none is
sent as `none` only for a breakpoint the IDE has nothing to do for on a hit; one that prints "Breakpoint
hit", the stack, or removes itself, is sent as `thread`, and the platform logs and resumes it as it
does any `NONE` breakpoint it is told of. *Stop every thread* on the debugger page decides what no
breakpoint does: an exception, a step, a pause. A bpd without the request refuses it, and every stop
holds what *Stop every thread* says, as before.

## Exception breakpoints

*Breakpoints → basedpython Exceptions*, with **On raise** and **On termination** checkboxes.
`DapXDebugProcess` supplies a line-breakpoint handler only, so `ByExceptionBreakpointHandler`
adds the other one and turns each checked box into a pydevd filter id.

basedpython changes which of those is worth defaulting to. The language has **checked exceptions**:
a program whose exception escapes `main` does not compile at all —

    error[unhandled-exception]: `final ValueError` can escape `main`, the entry point

— so the obvious reading is that `uncaught` can never fire. It can. The checker does not model
everything, and a `KeyError` from a dict lookup compiles happily and dies at runtime, where the
breakpoint stops on the right `.by` line. So the PyCharm default carries over: **On termination**
on, **On raise** off.

**A class of its own, under bpd.** *+* adds a breakpoint for one exception class and its subclasses,
as PyCharm's python exception breakpoints are added, with *Ignore library files* beside the two
boxes. It cannot go where *Any exception* goes: the platform's DAP client sends
`setExceptionBreakpoints` itself, with `filters` and never `exceptionOptions`, and a request of the
plugin's own would replace the platform's and could only arrive after `configurationDone` had let the
program run. So a class is bpd's own rule, sent through bpd's own channel (`ByBreakpointChannel`):
`exceptionClasses` in the `launch` — which is built after the handlers have registered every
breakpoint, so the rules are armed before the program's first line — and `bpd/setExceptionClasses`,
which replaces the rules alone, once the platform has the launch's answer and on every change after.
bpd answers each rule `verified`, `pending` (the program does not have the class yet; the rule is
held) or `failed` (an alias, not an exception class, or shadowed), and the plugin draws that on the
breakpoint. A bpd without the request refuses it by name, which is the feature being absent, and
debugpy is sent nothing.

## What this plugin used to do instead of the platform's DAP client

Until 2026.3 `ByDapXDebugProcess` overrode `sessionInitialized` without calling `super`, for two
gaps in the platform's client: a start the adapter *refused* was never reported or stopped, and a
`stopped` for the thread already on screen — the one DAP prescribes after `restartFrame` and `goto`
— was queued rather than applied, so the highlight stayed where the code no longer was and the next
Resume showed the stale position instead of running the program on. Both are fixed in the
platform's rewritten client (263.5153): it classifies and reports a failed start with the adapter's
sentence, and it applies a suspension for the visible thread at once, queueing only another
thread's. Measured live against bpd: *Reset Frame* on `main` moves the highlight to its first line
immediately, and the Resume after it runs the program on to the next breakpoint. The override is
gone, and everything is the platform's.

## Reset Frame

*Reset Frame* runs a stopped frame again from its first line. It is enabled under **bpd** and grey
under debugpy, whose pydevd reports `supportsRestartFrame: false`.

**It is not the JVM's Reset Frame.** There, resetting *pops* the frame: the thread returns to the
caller, the call can be made again, and the parameters are the ones it was originally given. CPython
has no such operation. bpd builds the nearest honest thing out of jumps, two ways, and picks between
them itself:

- **reset in place** — the frame's instruction pointer goes back to its first line, and the locals a
  fresh call would not have bound are put back to *unbound* rather than to `None`. The frame object
  is the one the program already had, and the caller is never touched, so nothing else on the
  caller's line runs a second time
- **rewind through the caller** — the frame is forced to return and the caller's line runs again, so
  the interpreter builds a frame that has never run. This is what serves a frame that has written
  over one of its own parameters: those slots are the only place what the call passed still exists

Measured: stopped inside `work(n)` where `n` arrived as `1` and the body had made it `101`, the
reset is refused because the frame rebinds a parameter, bpd falls back to the rewind, and the call is
made again with `n` back to `1`. What is never undone is a side effect the old frame already
performed, and no block cleanup runs — a `with` the frame was inside gets no `__exit__`.

**Any frame, not only the top one.** A frame below the top is reached by forcing the frames above it
out, innermost first, each made to return the way the rewind forces its own frame out — they are
gone rather than suspended. The plugin therefore asks nothing about *which* frame it is: every
refusal past "does the adapter offer the request" is bpd's, decided off the bytecode of the frames
involved before any of them is touched, and answered as a refused request this action reports.

This used to read "only the frame its thread is executing", which was true of bpd once — CPython
crashes rather than refuses when a frame that is not executing is moved. When bpd gained the unwind,
the plugin's own copy of that limit is what went on greying the action out on a caller.

Refusals are the request's own error response, and bpd marks them `showUser`, which the platform
shows as a notification — so a refusal a person asked for is not a button that did nothing. What a
restart really *did* — which locals were emptied, which frames were discarded, whether any held a
block open — comes back from bpd on the console, in one place rather than two.

### the bridge

`restartFrame` is a DAP request and `supportsRestartFrame` a DAP capability; bpd implements both.
Until 2026.3 the platform's DAP client connected neither to the IDE action, and the plugin supplied
the bridge through `XDebugProcess.getDropFrameHandler`. The rewritten client has its own —
`DapDropFrameHandler`, which offers a frame when the adapter advertises `supportsRestartFrame` and
the frame's `canRestart` is not false (bpd sends none, which DAP reads as true), and sends
`restartFrame` for it — so the plugin's is gone. Whether debugpy offers it is still pydevd's to say,
and it says no.

## Hot reload

You edit a file while the program is stopped, and the code in the process is not the code on your
screen. cpython says nothing about that — a traceback is rendered by `linecache` reading the file
**now**, so an edited file is shown with current text against old line numbers: correct numbers,
wrong text, total confidence. bpd already refuses to be part of it (it compiles a frame's file and
requires the frame's own code object to be in what comes out, or the answer is `not_the_same_code`
rather than a line), and hot reload is that comparison inverted: a mismatch is what makes a
replacement worth offering.

### the platform owns everything visible

`com.intellij.xdebugger.hotswap` is the platform's generic hot swap, added for the JVM and left
IDE-agnostic. It owns the whole UI — the floating toolbar that fades in over the editor the moment a
tracked file stops matching what is running, the button on it, the spinner, the tick, the success
balloon, the `XDebugger.Hotswap.Modified.Files` action and its shortcut. A plugin supplies two
things and no more: **what to watch**, and **what the button does**. That is the entirety of
`debug.hotswap`, and nothing in it draws anything.

The way in is `com.intellij.xdebugger.hotSwapInDebugSessionEnabler`, which the platform asks at
`processStarted` and which decides per session whether hot reload exists at all. PyCharm registers
no implementation of it — only IDEA's Java debugger and Rider do, and neither is here — so ours is
the only one in the IDE and the platform's defaults are what the user sees. It is gated behind
`debugger.hotswap.floating.toolbar`, which is on.

Offered for **bpd sessions only**. `bpd/replaceCode` is bpd's own request and debugpy has nothing
like it, so a debugpy session would raise a button whose only possible answer is that the adapter
does not know what it was asked. Decided from the backend rather than from an advertised capability,
for the reason [Reset Frame](#reset-frame) decides the opposite way: `restartFrame` is a DAP
capability an adapter announces in `initialize`, and there is no capability flag for a custom
request — nothing is on the wire to believe, so the thing that chose the backend is what says which
one it is.

### what the button does

One `bpd/replaceCode` per changed file. DAP has no request of its own for this and could not: its
`restart` throws the process away and starts another, and the whole point here is that the process
stays.

A replacement is a set of assignments to `function.__code__` and nothing else. The top level is
never re-run, no name is bound or unbound, and no object is created — so every reference the program
already holds is the one it held before, and it now runs different code. That is also why a class
needs no machinery: a method **is** a function object in the class dictionary, so rebinding its code
is seen by every instance that already exists.

What is found is every function object in the **process**, through a walk of the heap, rather than
every name in the module's namespace — which is the difference between reloading a module and
rebinding the names in its dictionary. Captured live against a real session: editing a `helper.py`
whose factory had already handed out a closure came back with `factory.<locals>.inner`, one object,
rebound beside `slow`. A namespace walk would have missed it and left a live closure running code
from the file it used to be.

bpd applies it exactly when **every difference between the two trees is inside the body of a
function that exists in both and takes the same arguments**, and nothing is ever applied partially —
a process half way between two versions of a file produces evidence about neither. A replacement
that cannot be made whole changes nothing at all and comes back naming *everything* that stood in
the way rather than the first thing, because a client fixing them one at a time is a client asking
this seventeen times.

### nothing on the console

A reload is something you pressed a button for, so its answer goes back to the button and none of it
to the console, which is the program's output.

- **Applied:** the platform's own tick on the button, and nothing else.
- **Refused:** a balloon with the reasons. They are bpd's sentences, one per refusal, carried in the
  answer as `said`, so the wording lives in bpd and the plugin does not re-render the eleven variants
  of `Unreplaceable`. e.g. `` `f` is stopped at line 3; let it return, then reload ``.

### the frame you are stopped in

The case people most want this in is stopped at a breakpoint *inside* the function just edited, and
the reload applies there, as HotSwap does on the JVM: the call that is stopped finishes on the code
it started with, and the next call runs the edit. That is not announced — it is what anyone pressing
the button expects — though bpd reports every such call in the answer (`still_running`).

bpd's own default is to refuse — until that frame returns the process runs two versions of one
function — and it applies only for a caller that asks by name (`evenUnderALiveFrame`). The plugin
asks: refusing left the button doing nothing in the one place it is pressed most. It is not a safety
question either way: assigning `function.__code__` under a live frame is *accepted* on 3.13 through
3.15.

### a program run in place

`by run --in-place` — what every `by run` the plugin starts is, when the `by` that runs it says its
`by run` takes the flag: the project's, in its language server's `initialize` answer, or on a run
target the target's own, asked with `by command-line-flags` once the target exists — runs the program against the project's own directories: a hand-written `.py`
is imported from where it is, and a `.by` from its transpile in `by`'s run cache, whose run directory
holds the runner and the map. There is no tree to restage into, and the map is never rewritten, since
every python the program starts reads it. So a reload writes nothing:

1. **Save**, as below.
2. **Ask `by` to transpile each edited `.by` again**, `by/retranspile` with the documents and the
   run directory — the runner's directory, read off the record. `by` checks each module out of the
   file on disk with the gate `by run` uses, in the configuration and environment the run recorded,
   writes the transpile into the run directory's `retranspiled/`, and answers with its place and the
   module's entry of the map's tables, as `by retranspile` prints it. Measured at 81 ms for a module
   of a django project. A `.py` needs nothing of `by`.
3. **One `bpd/replaceCode`** naming every edited file, with `by`'s answers as `retranspiled`, passed
   on as `by` wrote them. bpd checks each against disk as it checks the map before it compiles
   through it; a `.by` named without its answer is refused, since the code running is the transpile
   the run made.
4. **A module `by` refuses** — one that no longer checks, a `.by` added since the run started —
   hands bpd nothing, and the reasons are said in the balloon with the checker's sentences under
   them. Nothing is put back, because nothing the program reads was written.

Measured with real `by` and bpd (`ByBpdLiveSessionTest`): stopped between two calls of a function,
the function's `.by` edited to return 2 was applied and the second call printed 2, as was a `.py`
edited the same way, and the run directory changed only under `retranspiled/`.

### nothing you edit is the file that is running

Under a staged `by run` the program runs out of a tree in a temp directory, and every module in it arrived
there from the project: a `.by` because it was **transpiled**, a hand-written `.py` because it was
**copied**. `sys.path[0]` is that tree. Measured rather than argued — a project with a `helper.py`
beside its `main.by` reports both `__file__`s inside `/var/folders/.../T/.tmpXXXX/`.

So both kinds of file are restaged into the tree the same way. What bpd is then handed is the file
the user **edited**, not the copy: `by run`'s runner compiles a copied `.py` *as the project file*
(it is in `CARRIED` in `_by_project.py`), so frames and breakpoints name the file you are looking at
and no code object in the process is named after the copy. Handing bpd the copy got `NotLoaded` —
"no code has run" about the file the program was stopped in — on the first reload anybody tried. A
`.by` is resolved by bpd through the map to the generated python, and its answer then names the
`.by`. bpd also translates a copy's path itself, for clients that hand it the tree path.

### the route a press of the button takes

1. **Save.** The platform's collector tracks *documents*; what gets transpiled and what bpd compiles
   are files. Nothing in the platform saves in between, so without this an unsaved edit asked bpd to
   replace the file with the content it already had — and got back `applied`, with nothing changed,
   which the toolbar then reported as a successful reload. The user was told the process matched
   their screen when it did not, which is the one outcome this feature exists to prevent.
2. **Ask `by` what the tree should now hold**, through the language server, one file at a time —
   `by/transpileForBuild`, carrying the build directory the wrapper recorded. It answers with the
   generated python, the whole rewritten `_by_sourcemap.py`, and both digests. It **writes nothing**.
3. **Write it into the tree**, remembering every byte replaced.
4. **One `bpd/replaceCode`** over the edited files, with `remap` set when `by` answers that the
   map's line tables moved, and `evenUnderALiveFrame` set. A map rewritten only to list a re-staged
   copy — a `.py` reloaded alone — leaves the tables as they were, so it was wrong to set `remap`
   whenever a map was written, as this used to; a `by` from before the answer rewrote the map only
   when the tables moved, so from it a rewritten map still is a remap.
5. **On any refusal, put the tree back.** A tree holding code the process is not running is a tree
   that lies: bpd reads the map out of it to say which `.by` line a frame is on, and reads the
   generated python to prove a frame's code object is still in it. bpd is honest about the mismatch
   rather than silent — `not_the_same_code` — but it would be a session degraded by a write the
   *plugin* chose to make, on a file the user only edited in the editor.

### why the server and not `by` on the command line

Measured on a 97-file project at `by` HEAD: a full `by build` is 24.9 seconds, of which `by check`
is 8.5. A subprocess would pay project discovery and that whole check on every press of the button.
The language server has already paid both — it is holding the project database, warm, because it has
been answering diagnostics for this project all along — so what is left is one file's emit, about
165ms.

It is also the same binary: the server is started as `by server` from the configured `by`. Where it
is *not* the same — a user pointing the two at different builds — `_by_build.json` in the tree
records which `by` wrote it and the server refuses rather than emitting bytes the build would not
have. That record is also why the configuration cannot drift: `by run` takes its target version from
the interpreter it probed while `by build` takes it from the project, so a re-stage that re-derived
the configuration would emit different code in exactly the case that matters.

### why the map moves in the same message

Re-staging rewrites `_by_sourcemap.py` beside the generated python, so every `.by` breakpoint is
armed on a generated line that came out of the table it replaced. Both have to land before any
`__code__` is assigned — and the agent holds the GIL for the whole of one message and no longer, so
a debugger that sent the tables, the breakpoints and the replacement as three messages would leave
two windows in which another thread's logpoint is mapped through a table describing code it is not
running. One message has no window in it. bpd owns that ordering rather than the client.


## Log points

A log point is a breakpoint that logs an expression and does not stop. Nothing on the runtime side
needed building: the platform's DAP client sends `XLineBreakpoint.logExpressionObject` on as
`logMessage`, wrapped `{expr}`, and debugpy turns that back into a `print` inside the debuggee — so
the output arrives on the run console this plugin already attaches, exactly where a `print` would
have put it.

### Using one

1. **Turn on breakpoints over line numbers** — right-click the editor gutter, *Appearance |
   Breakpoints Over Line Numbers*. It is a toggle action in that menu, not an entry in the Settings
   dialog. Without it the gutter has no row *between* two lines, so there is nothing to hover. It is
   also forced off in Presentation and Distraction-free mode.
2. Hover the gutter **between two line numbers** in a `.by` file. A dimmed dot and an *Add Log*
   tooltip appear in the gap.
3. Click it. A **Log:** field opens in the gap. Type an expression — `x`, `f"n={n}"`, anything the
   debugger can evaluate.
4. **Enter** commits, **Escape** abandons. A log point you never fill in removes itself, so an
   abandoned click leaves nothing behind.

`Ctrl+Alt+F8` does the same from the keyboard: it adds a log point above the caret's line, or opens
the field on the one already there.

The other way in is the `print` inspection — Alt+Enter on a `print(…)` statement offers *Replace
print with a log point*, which deletes the call and leaves a log point in the gap it occupied.

### Which implementation you are looking at

This is the part that catches people out, and it caught the author out too.

The whole logpoints feature — gutter gap, inline editor, `Ctrl+Alt+F8` — ships in
`intellij.debugger.logpoints.*`, modules bundled with **IntelliJ IDEA's Java plugin**. PyCharm has
none of them, which is why this plugin implements the lot.

The **gap** is this plugin's in every IDE, IDEA included. It used to stand aside there, on the
reasoning that IDEA's implementation is the better one; it is, but it never appeared in `.by` files,
and a better implementation that does not appear is worse than a plainer one that does. A tie is
survivable because both gaps produce the same breakpoint through the same platform toggle —
`findFirstConfiguration` collects providers into a map keyed by id and takes the first available for
the line, so the winner is hash order and the `order=` attribute decides nothing.

The **inline field** does still defer, because two prompts would mean two fields over one log point.

Both can be forced with the registry key (*Help | Find Action | Registry…*):

    basedpython.logpoints.provider = auto* | plugin | ide

One thing this plugin's version needed that IDEA's silently relies on: `ByDebuggerEditorsProvider`.
A breakpoint type without an `XDebuggerEditorsProvider` gets plain text boxes for every expression
the IDE asks for — *Condition*, *Evaluate and log*, Evaluate Expression — and IDEA's inline log point
editor cannot open at all, because it builds an `XDebuggerExpressionEditor` and that will not take a
null provider. It extends `XDebuggerEditorsProviderBase`, not `XDebuggerEditorsProvider`: the
latter's `createDocument` is a compatibility stub that throws `AbstractMethodError`, so a provider
answering only `getFileType()` compiles and then dies the first time a field opens.

## Coverage

FEATURES.md §66 records line coverage as blocked by the same supposed upstream gap. It is blocked by
the same *actual* situation, and unblocked by the same discovery: coverage gathered on the generated
`.py` can be projected onto `.by` lines with `SOURCEMAP`. It would still additionally need a Python
plugin `CoverageEngine`, which the IDE target does not ship.
