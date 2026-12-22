# Changelog

## [Unreleased]

## [0.0.14] - 2026-12-22

### Added

- A run icon in the gutter beside each task of a `.pre-commit-config.yaml`, a lefthook file and a
  `pyproject.toml`'s `[tool.pyprojectx.aliases]`, green or red for how it last ran, as a test's is.
  *Run* from the editor's context menu runs the task on the caret's line. Both make the
  configuration the basedpython Tasks window does, so a run from either colours its row there.
- An agent using the IDE's MCP server can work in the debug session you are looking at: it lists
  the sessions, reads the stack and variables, evaluates, steps and runs whole debug scripts with
  bpd's own tools, named `bpd_…`, and the IDE shows each move it makes. Breakpoints, starting and
  stopping stay yours. It needs the bpd this version bundles or a newer one, and a program started
  with Debug on this machine.

### Changed

- The plugin needs a paid licence for a JetBrains IDE: IntelliJ IDEA Ultimate, PyCharm Pro or
  another commercial IDE. In a free tier it is disabled, and it is enabled again once a
  subscription is activated.
- Data flow in the debugger is on by default: while a bpd session is stopped, the branches below
  the stop line are answered and code that will not run is greyed. The switch is under
  *Settings | Languages & Frameworks | basedpython*, beside the debugger backend.
- In the basedpython Tests window a `.py` or `.pyi` test file has the Python icon, and a `.by` one
  the basedpython logo, where every file had the logo. A test that has not run yet is a grey ring
  the size of the pass and fail icons, rather than a small dot.
- Bundles `by` and `buff` from basedpython 0.0.10b1, a pre-release, and `bpd` from
  basedpython-debugger 0.0.1a9, where 0.0.13 bundled 0.0.9 and 0.0.1a8. A `by`, `buff` or `bpd` in
  the project's venv is still used first.

### Fixed

- The bpd debugger works on Windows, where starting it was refused: `by run` starts `bpd.exe`
  itself there rather than a shell script. A program's child processes are not debugged there yet.
- A directory marked Excluded, and the names in a module's *Exclude files*, are left out by `by`
  too: Find Usages no longer lists usages in them, and project-wide checks no longer report them.
  Source and test source roots are sent to a `by` that takes them, as the bundled one does, which
  resolves imports from them beside its own roots, and are passed as `--source-root` to the
  `by run`, `by repl` and `by build` the plugin starts, so a program imports from them as the
  editor does.
- A rule's inspection page shows the rule's documentation again when one open project has a `by` or
  `buff` older than 0.0.9: that one answered without documentation and blanked the pages for every
  project.
- A name in backticks is drawn as code, or in single quotes where only plain text is drawn, rather
  than with its backticks: in a breakpoint's tooltip and the Breakpoints dialog, in why a debug
  session or a recompositions watch did not start, in why a refactoring was refused, and in the
  messages of a `by run` configuration and its gutter icon.

## [0.0.13] - 2026-12-15

### Added

- Each of `buff`'s rules is an inspection, under *Settings | Editor | Inspections | basedpython |
  buff rules*, by linter: `unused-import (F401)` under *Pyflakes*. A rule is on where `buff`'s
  default selection has it. Switching one on or off there reaches `buff` above the project's
  `[tool.ruff.lint]`, and a severity given there is how its problems are drawn. It needs `buff`
  from basedpython 0.0.9 or newer.
- `pyproject.toml`, `ruff.toml` and `.ruff.toml` are completed and documented from what `buff` and
  `by` say of them: each of `buff`'s tables offers its own options, with Quick Documentation of
  each (its description, type, default and an example), a value offers its option's choices, and a
  rule selector offers every rule code, linter and category `buff` has, each documented.
  `[tool.basedpython.rules]` offers `by`'s rules and their levels, each documented by `by`. Only in
  a project with basedpython in it, and there ahead of PyCharm's Ruff plugin, which completes them
  from a stock ruff and so never offered `buff`'s own rules, as `BY001`.
- The codes of a suppression comment are completed: `by`'s lints inside `# ty: ignore[...]`, and as

  `ty:` and the name inside `# type: ignore[...]`, each with its default level and documentation;

  `buff`'s rule codes inside `# noqa:` in a `.by` file, each with its name and documentation,

  switched off with *Completion of rule codes in noqa comments* on the settings page. It needs `by`
  and `buff` from basedpython 0.0.9 or newer.

### Changed

- Bundles `by` and `buff` from basedpython 0.0.9, where 0.0.12 bundled basedpython 0.0.8, and
  `bpd` from basedpython-debugger 0.0.1a8 as before. `buff`'s rules as inspections, completing and
  documenting `pyproject.toml`, completing the codes of suppression comments, and the rules'
  documentation need basedpython 0.0.9. A `by` or `buff` in the project's venv, or one *Download
  Prebuilt by Binaries* fetched, is used before the bundled one, so one older than 0.0.9 there
  lacks them.
- A rule's inspection is described by the rule's documentation, as `by explain rule` and
  `buff rule` print it, where it was a one-line summary.
- *Explain rule* shows the rule's documentation rendered as Quick Documentation renders, in a
  popup that can be resized and scrolled, where it showed the markdown as it was.

### Fixed

- Alt+Enter on a diagnostic of a rule leads to the rule's inspection as on any inspection's
  problem: an *Inspection 'rule' options* entry where the server offers no fix, and the options
  under each fix it offers. They were only under *Explain rule*, where *Fix all* would have
  explained the rule once for each of its problems.
- A diagnostic of `buff`'s offers *Explain rule* again. Since 0.0.10 only `by`'s codes were taken
  for rules, so `F401` was offered none.
- A redraw of basedpython's inlay hints that failed no longer stops every later one in that project:
  `by`'s refreshes after it, sent when the venv, its settings or watched files change, redrew
  nothing until the project was reopened. Switching scope ends or a kind of hint on or off redraws
  at once.

## [0.0.12] - 2026-12-14

### Added

- Under bpd, *Reset Frame* at an exception stop retries the call: the exception is let go, every
  frame it leaves runs its own cleanup, and the caller runs the line of the call again. The console
  says which exception was discarded, that the caller's whole line runs again, that nothing the
  failed call did is undone, and which breakpoints on that line will not fire this pass.
- A stop made by a catchpoint or a data breakpoint says what it caught at the top of the Variables
  view, where an exception's message goes: the event and its arguments, or the key, the function
  that wrote it and both values. A catch on a thread with no Python frame, which has no frame to
  show it on, says it on the console.
- *Run | Attach to Process* offers bpd for every local CPython 3.14 or newer, a `.by` program under
  `by run` or a plain Python one. bpd attaches through PEP 768 and finds a basedpython program's
  source map itself, so breakpoints and frames are the `.by` file's. Stop gives the program back
  running. The `bpd` used is the one in the program's venv, else the project's, the bundled one, or
  the one on `PATH`. It needs `bpd` 0.0.1a8 or newer, and on macOS one signed to debug other
  processes, as the published ones are.
- Under bpd, *Stop When Written* on a value in the Variables view, Watches or an evaluation's result
  stops the program the next time something writes to it, from anywhere: a global, an attribute or
  a dict entry. The data breakpoint is listed with the others, where its condition and suspend
  policy are set, and it lasts as long as the session. A value bpd cannot watch, such as a function's
  local, says why. It needs `bpd` 0.0.1a8 or newer.
- Catchpoints, under bpd: the Breakpoints dialog's *basedpython Catchpoints* stop the program before
  it does something, wherever in the program or its libraries that happens. A catchpoint names an
  audit event: `open`, `socket.connect`, or a whole family such as `subprocess.*`. Each can stop on
  only the nth event, from the nth on, or on every nth, and has the usual condition, log expression
  and suspend policy, read against the event's `event` and `args`. They are armed before the
  program's first line, and each says whether bpd armed it and on which events, or why it did not.
  An event the program raises itself through `sys.audit` is marked as such. Catchpoints need `bpd`
  0.0.1a8 or newer.

### Changed

- Bundles `by` and `buff` from basedpython 0.0.8, where 0.0.11 bundled basedpython 0.0.7, and `bpd`
  from basedpython-debugger 0.0.1a8, where it bundled 0.0.1a7. *Attach to Process*, *Stop When
  Written*, catchpoints and retrying a call at an exception stop need 0.0.1a8. A `bpd` in the
  program's or the project's venv is used before the bundled one, so one older than 0.0.1a8 there
  lacks them.

### Fixed

- An exception class breakpoint no longer ticks *Any exception*. The first time a class breakpoint
  stopped the program with *Any exception* unticked, the platform ticked it and saved it, and from
  then on every raised exception stopped the program. With it unticked again later, a class
  breakpoint's stop was let go unseen. Both are fixed, and the stop is shown.

## [0.0.11] - 2026-12-12

### Added

- In a `.by` file, the status bar's indent entry shows the basedpython icon when `buff` set the
  indent. Its tooltip names the configuration file and the line length, and its popup opens that
  file or the basedpython code style page.
- A *by compile* run configuration compiles the project's `.by` and `.py` modules, or the files it
  names, to native CPython extensions, with a checkbox for each of `by compile`'s options and an
  output directory. Its output is in the run console, each place linked. Run Anything runs
  `by compile …` too.
- *Compile to native extensions* under *Modify options* of a `by run` configuration runs the program
  with `by run --compiled`. *Run with Coverage* refuses it, as `by run` does, saying which option to
  turn off.
- Each input in the *basedpython Console* is drawn as a card, its output inside it, as the terminal
  draws each command: its number on the frame, how long it took when it ran, and *Refused* in red
  when `by` refused it, so a refused `rate = 0.3` no longer looks like any other line. It needs a
  `by repl` that takes `--events`; with an older one the console looks as before.

### Changed

- *Settings | Editor | Code Style | basedpython* lists what `buff` formats the open `.by` file with,
  a value to a row: line length, indent, quote style, line endings and the configuration file they
  come from. It was one sentence in a single *buff* tab, under a *Set from…* link that did nothing
  useful there, with the explanation floating in the middle of the page. Under the values, a
  preview shows a sample as `buff` formats it for that file, with the right margin at its line
  length. It needs `buff` from basedpython 0.0.7 or newer; with an older one the page shows no
  preview.
- *Import a name with*, how an auto-import brings in a name from a module the file imports nothing
  from yet, is in an *Imports* group of its own on the basedpython settings page, no longer among
  the `by` server's settings, and is on *Settings | Editor | General | Auto Import* as well, beside
  basedpython's other import options. A change made on either page holds, and `by` restarts to use it.
- Bundles `by` and `buff` from basedpython 0.0.7, where 0.0.10 bundled basedpython 0.0.6, and
  still `bpd` from basedpython-debugger 0.0.1a7. The `buff` of basedpython 0.0.6 has no request
  that formats a sample, so the code style page's preview needs 0.0.7. A `buff` in the project's
  `.venv` is used before the bundled one, so one older than 0.0.7 there shows no preview.

### Fixed

- *Execute Selection in basedpython Console* when it has to start the console no longer sends the
  first input twice on one line, once unframed, which `by repl` read as a syntax error.

## [0.0.10] - 2026-12-07

### Added

- Shift-click, Cmd/Ctrl-click and Shift-arrows select several tests in the *basedpython Tests*
  window and in a `by` run's results. Run and Debug run every selected test, in one run for each
  command they need: a staged `.by` and a plain `.py` test, or pytest and Django's runner, are run
  apart. *Copy Error Report* copies every selected report, and the selection is kept when the tree
  is refreshed.
- `by`'s row in the *Language Services* status bar popup has *Show Server Log*, which opens its
  console in the Services tool window, and the settings, as the IDE's own servers' rows have, and a
  click on the row opens the settings. Restart and stop act on `buff` too, and a `buff` that stopped
  marks the row as an error and says so.
- The *basedpython Tests* window says when `by`'s collection failed because of an error, *Collection
  failed due to an error*, with a link that shows the collection's output: a `conftest` that does
  not import, where the tests are then read from the text, an error that is no file's, or a test
  module pytest could not collect.

### Changed

- The tests are collected by `by` alone, which collects even where `by check` finds errors; the
  window no longer runs `by run pytest --collect-only` or `python -m pytest --collect-only` itself.
- *Collect Again* on its toolbar has `by` collect every project's tests again with pytest and shows
  what it found. While `by` collects, the tree stays as it was and says *collecting…*. Collect Again
  becomes *Stop Collecting*, which cancels the request, as the progress in the status bar does.
  Where the tests are read from the text, the tree shows pytest's tests until a test changes, and the
  banner and *View Collection Output* are about that collection. With a `by` older than 0.0.6,
  Collect Again only reads the tests again.
- *View Collection Output*, now on the toolbar, shows what `by`'s last collection of the project ran
  and wrote: the command, quoted for the shell with how to run it by hand, its directory, exit code,
  duration, start and output, saying where `by` cut it short, and where none has finished, why. It
  needs `by` 0.0.6 or newer.
- Bundles `by` and `buff` from basedpython 0.0.6, where 0.0.9 bundled basedpython 0.0.5, and
  still `bpd` from basedpython-debugger 0.0.1a7. basedpython 0.0.5 collects no tests where `by check`
  finds errors, has no request to collect again, does not say when a collection starts and keeps no
  collection's output, so the banner, Collect Again and *View Collection Output* need 0.0.6. A `by`
  in the project's `.venv` is used before the bundled one, so one older than 0.0.6 there needs
  upgrading for these.

### Removed

- The basedpython status bar widget: the *Language Services* popup has everything it had. A `by`
  that cannot be found is still reported by the banner above `.by` files.

### Fixed

- A file the *basedpython Tests* window lists as pytest collected it, though it was edited since,
  reads *edited since collected*. It read *unsaved, as last saved*, which was wrong just after a
  save, until the collection that save asks for ends.

## [0.0.9]

### Added

- A `by` run's results show the selected test as a card right of the tree, in place of pytest's
  text: its outcome, name, parameters as chips and duration; *What failed*, the exception, the
  failing line as code in the file's own colours, and pytest's explanation, with the platform's diff
  of the two sides of a failed `==`; *Where*, each frame a link with its source line, its arguments
  and locals, library frames folded, each chained exception as *Caused by* or *While handling*, an
  exception group's members and a teardown that failed too; and what the test captured, its output,
  its log records by level and its warnings, each linked to where it was raised. A skip, an xfail and
  an xpass say their reason, and a skip where it was skipped and where it was raised, such as in a
  fixture. Where pytest cut its explanation short the card says so, the whole diff being below it.
  A function of a `.by` is named as the `.by` names it. *Show pytest Output* brings back the console;
  Run, Debug, *Jump to Source* and *Copy as Text* are above the card.
- The run's root and each suite show a summary: how many tests had each outcome, the slowest tests,
  failures grouped by exception and warnings by category, and the session: Python and pytest's
  versions, the rootdir and config file as links, the plugins, how many pytest-xdist workers ran the
  tests (*2 of 16 asked for*), and the arguments.
- *Accept Actual* on the card of a failed `==`, and in its diff, whose expected side becomes
  editable, writes the actual value over the right side, in a `.py` or a `.by`, as one undoable
  command, for any value Python can write as a literal. A string keeps its quotes and prefix. It is
  not offered for a parametrized test, a subtest, an assertion in a loop or one another test of the
  run failed at too, and the card says why; for an assertion in a helper the test calls it says other
  tests may run it with other values.
- pytest's subtests and unittest's `subTest` are nodes under their test, each with its own card, its
  message and keywords as chips. A test that failed through its subtests is marked at its first failed
  subtest's line, and *Rerun Failed Tests* runs it again.

### Changed

- *New Project → basedpython*, in IntelliJ IDEA's wizard and PyCharm's dialog, has `by init` write
  the project, an application, a library, or a Django project laid over `by init`'s library, and
  opens the file it starts from. The project has the basedpython build backend, a `src` layout and
  an entry point `by run` runs; the wizards wrote a template of their own, a `src/main.by` that
  `by run` did not find and no build backend, so `uv build` made a wheel with none of its code in
  it. Where `by init` refuses, as in a directory that already has a `pyproject.toml`, it says why,
  and in PyCharm an interpreter older than the Python `by init` wrote the project for is warned of,
  where uv refused to install the project into it and nothing said so.
- Bundles `by` and `buff` from basedpython 0.0.5, where 0.0.8.2 bundled basedpython 0.0.4, and
  still `bpd` from basedpython-debugger 0.0.1a7. basedpython 0.0.4 sends none of the reports the
  card, the summary and *Accept Actual* are drawn from, nor a subtest as a test, so a run with it
  shows pytest's text in the console. A `by` in the project's `.venv` is used before the bundled one,
  so one older than 0.0.5 there needs upgrading for these.

### Fixed

- A `.py` or `.pyi` file basedpython treats as its own is read in the encoding its coding cookie
  declares, as Python reads it; a file declaring latin-1 was read as UTF-8, its `é` a replacement
  character.
- A test whose call failed and whose teardown then raised is marked at the call's line, where it was
  marked at the teardown's.

## [0.0.8.2]

### Fixed

- Debugging a program no longer ends at once with *Process finished with exit code 143*. Bundles
  `bpd` from basedpython-debugger 0.0.1a7, which reads the `_by_project.py` basedpython 0.0.4 writes
  for every run; 0.0.8 and 0.0.8.1 bundled 0.0.1a5, which refused to launch any of them. A child
  process the program starts is also taken up at once while the program waits for it, where on Linux
  it could take a minute. A `bpd` installed in the project's environment beside `by` is used before
  the bundled one, so one at 0.0.1a5 there needs upgrading too.

## [0.0.8.1]

### Added

- A right click on a scope end, the dimmed `╰ if x` line after a block, offers going to its header,
  hiding scope ends, and their settings. *Settings | basedpython | Inlay Hints* has *Show scope ends*,
  the same switch as *Other | basedpython | Scope ends* under *Settings | Editor | Inlay Hints*, until
  now the only place to turn them off.

## [0.0.8]

### Added

- A test's gutter icon shows how it last ran, red or green, as in Java and Kotlin; a test class, and a
  parametrized test, shows the worst of the tests under it. The result is found again after the lines
  above the test have changed, and whether the run was in place, staged or on a run target.
- Each case of a parametrized test has a run icon on its row, which runs that case alone, and is a node
  under its test in the *basedpython Tests* window.
- The line a test failed on is marked, as in Java and Kotlin: the assert in the test, or its call
  that failed further down, with the failure's first line on it and all of it on hover, and fixes to
  run or debug the test again. The deepest line of the project's own code it failed in, an assert in
  a helper or a fixture that raised, is marked too while its file is open. The mark stays on its
  statement as lines are typed above it, and goes once the test passes. It is the *Failed test line*
  inspection, under basedpython.
- Above each test that has run in the IDE, how long its last run took and how long ago, *12 ms, 2 min
  ago*; a click selects it in that run's tab, or lists its recent runs when the tab is gone or hides
  passed tests. A test whose last ten runs both passed and failed says *failed 3 of last 10 · run until
  it fails*, and a click runs it again and again, up to 100 times, until a run fails, showing which run
  it is on; a click on that, or the progress's cancel, stops it. A parametrized test sums its cases.
  Both are under *Test run history* in the code vision settings.

### Changed

- Bundles `by` and `buff` from basedpython 0.0.4, where 0.0.7.2 bundled basedpython 0.0.3, and
  still `bpd` from basedpython-debugger 0.0.1a5. basedpython 0.0.3 names neither the cases of a
  parametrized test nor the tests a pytest-xdist worker runs, so those had no node in the tree, and
  gives no summary of an error pytest raised collecting a file.
- `buff` is part of `by` as far as the IDE shows: it runs whenever `by` does, from the `buff` beside
  the `by` that runs (or `uv run buff` where `by` is run by uv), and it has no section of its own on
  the basedpython settings pages and no row in the Language Services widget. Its features —
  formatting, lint fixes and their documentation — are among `by`'s. A `buff` path, switch or
  arguments set before are no longer read, and a `by` with no `buff` beside it says so.
- A `.py` or `.pyi` file basedpython treats as its own keeps the Python icon, in the project view,
  editor tabs, file lists, *Go to* and *Find Usages*. It had basedpython's logo, which made a
  project's Python modules look like its `.by` ones, though nothing transpiles them.

### Fixed

- The *basedpython Tests* window marks a file *unsaved* as soon as it is edited, while `by` collects
  with pytest; the mark never came, as `by` says nothing of an edit then.
- A test module made outside the IDE, by a shell or a tool, is in the *basedpython Tests* window once
  `by` collects it, rather than only after the next change to the tests.
- A test's run icon follows a change to its collection made in another file, such as a `conftest`
  that parametrizes it: it offered to run the cases the collection had before.
- A file pytest could not collect goes, from its node in the *basedpython Tests* window, to the line
  the error was raised at, rather than to the top of the file.
- *Collect tests with: static* stops `by` running pytest's collection in the background, and the tree
  follows typing again; `by` still imported the test modules each time one changed.
- `by` starts once a project opened untrusted is trusted; it started only once a file was opened.
- Until `by` has listed the tests, the *basedpython Tests* window says it is waiting for `by` to start
  or to list them, or why it cannot: the project is not trusted, with *Trust Project…*, `by` is
  switched off or has no binary, with *Open Settings*, or `by` stopped, with *Restart by*. It said
  *No tests found.*, and in a project not trusted it said so for good.
- The window follows `by`'s word that the tests changed at once; it waited 300 ms after a file's word
  and 500 ms after the project's before asking again, as well as what `by` waited itself.
- `by` is no longer asked for the project's modules twice a second while it is working out the tests
  for the first time.
- A row of the *basedpython Tests* window for an error pytest gave has all of pytest's report as its
  tooltip, and *Copy Error Report*, or Copy, copies it; the row shows the one-line summary `by` gives
  of it, such as the exception that stopped the module importing.

## [0.0.7.2]

### Fixed

- Hovering an inlay hint whose tooltip has code in it no longer reports an error ("Read access is
  allowed from inside read-action only"). The tooltip is converted in the background the first time
  it is hovered.
- A test run under pytest-xdist has its tests in the tree, each in the one node of its file, with a
  `by` whose reporter tells them apart, which 0.0.3 does not yet. The tree was empty, and each test
  reported an error ("Attribute 'name' is not specified in service message").

## [0.0.7.1]

### Added

- A *basedpython Django* tool window: a Django project's apps with their models, fields and
  relations, admin, the views its routes reach, forms, signal receivers and management commands,
  each opening where it is written. It needs a `by` that answers `by/djangoStructure`, and says so
  until one does.
- Django gutter icons: a view's routes and templates, a `path()`'s view, a model's admin and an admin's
  model, and the views rendering a template.
- A *basedpython manage.py* tool window, which *Tools | Run manage.py Task…* opens. *Now* shows every
  `manage.py` command the IDE is running: where `runserver` serves, its reloads, requests and failed
  reloads, a migration's progress, a command waiting for an answer, what Django says is to be done
  with a link that does it, and how the last commands ended. *Commands* has a command line with the
  project's commands, starred and recent ones, and a form for a command's arguments, which change each
  other; the list and the form need a `by` that answers `by/djangoStructure` and `by/djangoCommand`.
- A *Django Server (basedpython)* run configuration, made once for a Django project, and *Tools |
  Django Console*.
- `manage.py` commands run from the window or Run Anything have a terminal, so `createsuperuser` works.
- The Endpoints view's *HTTP Client* and *OpenAPI* tabs for basedpython routes.
- Folding in a Django template, and its blocks in the Structure view above the HTML, from `by`.
- *Django* in the New Project wizard, `django-stubs` among its dev dependencies so `by` reads Django
  without false errors; *New | Django App*, a model diagram with the Diagrams plugin,
  and `DATABASES` as data sources with the Database plugin.
- Special methods a class does not have yet, `__exit__`, `__iter__`, `__add__` and the rest,
  complete whole in its body, with their imports, from a `by` that offers them.
- Run icons and *Run* for tests in a `.py` basedpython serves, which in IntelliJ IDEA had no way to
  run from the editor.
- Django's test runner, `manage.py test`, for a Django project without pytest-django, chosen by `by`
  or in *Settings | basedpython | Tests*, with tracebacks, navigation and *Rerun Failed Tests*.
- Programs run in place, with a `by` that runs them so: a run configuration, a test run, coverage,
  a debug session and the basedpython Console run the program against the project's own
  directories rather than out of a copy of the project in a temporary directory. A python the
  program starts imports the project's `.by` modules too, so `runserver`'s reloader child and
  `subprocess` work, and a breakpoint in a project file stops in such a child; tests are named and
  run by their `.by` files (`tests/test_calc.by::test_add`), and `--lf` reruns the tests that
  failed. Hot reload of a debugged program run in place has `by` transpile each edited `.by` again
  and writes nothing itself. A `by` that does not run programs in place runs them as before. On a
  run target the target's own `by` is asked how it runs a program, so a container or a remote
  machine whose `by` runs programs in place runs, tests and debugs them in place too.

### Changed

- *Treat .py and .pyi as basedpython*, formerly *Treat .py as basedpython*, re-types a `.py`'s `.pyi`
  stubs along with it, which were left to the Python plugin, or to TextMate without one. A stub is
  still a stub: no run icon, breakpoint or basedpython-syntax live template.
- The *run BookTest* and *run test* code lenses of a Django test are no longer drawn above a test the
  gutter's icon runs, which has the test tree, tracebacks, rerun and the debugger. They stay where the
  gutter runs none.

### Fixed

- Run icons, inlay hints and what else is drawn from `by` no longer stay missing until the next edit
  when `by` answers nothing for a few seconds, as it may while it starts: they are drawn once it
  answers. Run icons hold a highlighting pass up for two seconds at most, where it was two a line.
- With a `by` that runs programs in place, a `.py` test run from the editor runs through `by run`, as
  a `.by` one does, and a directory holding both kinds is one run.
- A project opened for the first time no longer starts `by` and `buff` in the IDE's own install
  directory, serving that instead of the project, and then a second pair beside them once its
  module appears: both run in the project, given its directory until it has base directories, and
  are restarted onto them when they change. Its tests are listed from the start.
- Live templates in basedpython's own syntax — `enum class`, `data class`, `let` and the rest — are
  no longer offered in a `.py`, which is plain Python. There `enum`, `dataclass` and `protocol`
  complete to the class Python writes, with its imports, from a `by` that offers them. In a `.by`,
  `enum` writes a `case` member and `cdef` a class method (`class def`).
- With several projects open, editing a file in one no longer sends it to `by` and `buff` in the
  others, where `by` showed *ty encountered a problem* on each edit.
- A program debugged under bpd runs in the directory it was started from, as it does with no
  debugger, rather than in the directory `by run` transpiled into.
- Hot reload of a hand-written `.py` alone no longer tells bpd to read the build's line tables
  again, which they had not moved.
- In a python a debugged program starts, under debugpy, the environment's own `sitecustomize` runs
  again when `by run` puts one of its own ahead of the debugger's.
- With several projects open, the IDE no longer reports *Attempt to take read lock* while it paints an
  editor of a `.py`, as the Jupyter minimap did: the project a `.py` is typed by is found without a
  lock.
- *Stop* ends what a program started and left running, on macOS and Linux, where the run stayed
  running until that ended by itself and a second *Stop* did not reach it.
- What bpd says of a refused *Reset Frame* or *Jump to Cursor*, or of a hot reload, is shown as it
  wrote it, where `<module>` was read as a tag and vanished.

### Removed

- The `ovr` live template. `by` completes each member a `.by` class can override to the declaration
  *Override Methods* writes, its body selected to type over, as Kotlin completes `override fun`.

## [0.0.7]

### Added

- basedpython for Python projects that do not name it. A banner above a project's `.py` and `.pyi`
  files asks *Use basedpython for Python files?*: in *This project*, in *All projects*, or *Not
  here*. A project's answer is kept in its workspace file, not in anything committed; the IDE's is
  on *basedpython Defaults* (ask, always, never), and each project can answer otherwise on its own
  page. A project that names basedpython itself uses it whatever was chosen. Before, such a project
  got nothing at all, `by` and `buff` included, until a marker was written into it by hand.
- *Settings | basedpython | Inlay Hints*: every kind of hint `by` computes, grouped into families,
  each with a description and a preview of an example with the hints drawn as the editor draws
  them, by the modes on the page before Apply. Hold the push key over the preview to see the hints
  set to show while it is held, and click a hint to find its kind. A family, or several kinds, can
  be set at once, from the switch, the right-click menu or Space. The kinds are `by`'s own list,
  from `by/inlayHintCatalog`, so a kind `by` adds can be configured without a plugin release.
- Stub icons in the gutter: *Has stub in x.pyi* on each declaration a module's stub declares too,
  *Stub for A.f in x.py* on each declaration of a stub, going there on a click, or offering the
  places when there are several (overloads, `sys.version_info` branches). In `.by`, `.byi`, `.py`
  and `.pyi` files alike, library and typeshed stubs included, from `by/documentCounterparts`. In
  PyCharm they take the place of its own stub icon, so a declaration has one. Go to Related Symbol
  offers the same counterparts, and the other module from anywhere in the file.
- Inlay hints drawn as lines of their own, above or below a line, for any kind `by` places that
  way: a member a stub declares and its module lacks is drawn where the module would declare it, as
  faded, highlighted code. The settings page's preview draws them too, under the stub an example's
  hints come from.
- basedpython in PyCharm's New Project dialog, in its Python group beside *Pure Python*, with the
  interpreter choice every Python project there gets. With uv, the new environment is synced from
  the project's `pyproject.toml` and so has `by` from the start.
- Inlay hints in django templates: the type a `{% for %}` binds (`: Book`) and the file an
  `{% extends %}` or `{% include %}` resolves to, each with its own setting under
  *Settings | basedpython | Inlay Hints*.
- Django template editing: *Comment with Line Comment* writes `{# … #}` and *Block Comment*

  `{% comment %}` … `{% endcomment %}` rather than an HTML comment django renders into the page,
  and typing `{%`, `{{` or `{#` closes the tag around the caret.
- Line breakpoints in django templates, on the lines a tag or a variable starts on, for bpd to stop
  on while django renders the template.
- Debugging the child processes a program starts, each in a session of its own beside the
  program's: `manage.py runserver` is debugged in the process that serves the requests, without
  `--noreload`. *Settings | Build, Execution, Deployment | Debugger | Debug the child processes a
  program starts*, on by default; bpd only, and not on a run target. A server that reloads keeps
  one tab for its child.

### Changed

- Bundles `by` and `buff` from basedpython 0.0.3 and `bpd` from basedpython-debugger 0.0.1a5,
  where 0.0.6.1 bundled basedpython 0.0.1 and basedpython-debugger 0.0.1a4. basedpython 0.0.1 has
  neither the inlay hint catalog the *Inlay Hints* page lists nor the stub counterparts the gutter
  icons come from.
- A new project's files are not written over files already in its directory.
- The basedpython settings page is laid out a section per server: whether `by` or `buff` runs, its
  binary, its arguments and its features together, greyed out as a whole when it is off. It fits
  the Settings dialog at its default size, where the path fields and Test buttons ran off the right
  edge. Under each binary it says what will actually run, including when a path set there cannot
  be run and another is used instead, and Test answers there rather than in a message box. Inlay
  hints and each server's features fold away, and the inlay hints can all be set at once.
- A project with no basedpython in it, neither a marker nor a `.by` file, no longer offers
  basedpython's commands (14 were offered in a Cargo project, each of which could only fail there),
  nor the Modules settings page outside Python projects; its basedpython settings page says the
  servers start only for `.by` files there.
- A missing `by` or `buff` is one notification naming both, with *Configure…* and *Download*.
- The welcome and the offer to set up the git merge driver are suggestions, in a notification group
  of their own that can be switched off without silencing errors. The setup offer can be turned
  back on in Settings after *Don't ask again*.

### Fixed

- *Return types* inlay hints follow their setting: the plugin called them by a name `by` does not
  use, so turning them off did nothing and `by` reported the name as an unknown option. Return-type
  hints already set under the old name keep their setting.
- Enter with nothing but whitespace before the caret keeps the caret's column, as it does in a
  `.py` file: on a blank line backspaced out of a suite the new line no longer goes back into it.
- With *Treat .py files as basedpython* set to always, PyCharm's type evaluation no longer logs
  errors in its own name: the plugin had taken over the in-memory `dummy.py` PyCharm parses
  expressions into. Only a project's own `.py` files, and copies of them, are basedpython now.

## [0.0.6.1]

### Added

- Exceptions and UI freezes the IDE blames on the plugin can be sent to its Marketplace page, from
  the error dialog's *Report to third-party plugin*, or in the background when *Send error reports
  to JetBrains automatically* is on, freezes with their thread dumps, where the dialog had nowhere
  to send them.

### Changed

- The basedpython icon is a `b` over its reflection, a `p`, with a dark variant that stays visible
  in a dark theme.

### Fixed

- Debugging under `bpd` uses the `bpd` bundled with the plugin when the project's environment has
  `by` but not `basedpython-debugger`, where it refused with *bpd was not found*. When there is no
  `bpd` at all, the message names `basedpython-debugger` as the package to add.

## [0.0.6]

### Added

- Test, `by build` and `by check` configurations run on Docker, SSH and WSL run targets, as `by run`
  configurations already did, and paths in the test tree link back to the project. `by run` and
  test configurations debug there too, under `bpd`, which connects back to the IDE from the target.
  *Rerun Failed Tests* reruns on the target.
- *Refactor | Invert Boolean* on a boolean variable, parameter or function in a `.by` file gives it
  the opposite meaning under a `not_` name and negates every use, with the name checked by `by`, a
  preview and one undo.
- *View | Context Info* (Alt+Q) in a `.by` editor shows the header of the class or function the
  caret is in.

### Changed

- Bundles `by` and `buff` from basedpython 0.0.1, its first stable release, and `bpd` from
  basedpython-debugger 0.0.1a4, where 0.0.5 bundled basedpython 0.0.1b2 and basedpython-debugger
  0.0.1a3, which cannot debug what `by` 0.0.1 builds. The plugin now compiles and tests against
  IU-263.7307.112.
- *Rename* checks the new name as it is typed, so a keyword is refused with `by`'s reason before
  anything is renamed, and suggests names from what the symbol holds. Renaming a method offers its
  overrides, renaming a parameter the same parameter of each override, and renaming a class the
  module named after it, each kind in a dialog of its own. The undo step, dialog and preview name
  what is renamed, *Rename method 'speak'*, where they said *By Renamed Name*.
- Turning off *Find Usages*' *Show Import Statements* hides the `.by` usages in imports.
- A popup of several targets, such as *Choose Implementation*, names each by what it declares, with
  its kind's icon and what declares it, where each was named by its file: `area (shapes.by)` three
  times.
- *Stop* ends a `by run`, test, build or check run with a SIGTERM that `by` passes on to the
  program, which can clean up, print its last lines and exit with its own code, where it killed the
  whole process tree and the program heard nothing. A second *Stop* kills the tree. On a Docker
  target *Stop* ends the program at once, where it waited out Docker's timeout and ended in
  SIGKILL. A `.by` debug session stops the same way when `bpd` says it passes the signal on. In the
  *basedpython Console*, *Stop* and *Interrupt* signal `by repl` alone, where *Interrupt* interrupted
  the input twice.

### Fixed

- A `.by` log point keeps its *Log:* box across a restart, and unloading the plugin with a `.by`
  breakpoint set no longer logs an error.
- Backspace right after typing `"""` in a `.by` file takes back the empty literal, where it left
  `""|"""`.
- A string `by` marks as a regular expression is injected as one in IntelliJ IDEA without the Python
  plugin, where nothing was injected.
- Alt+Enter in basedpython injected into a string asks `by` about the file around it, where `by` was
  sent the fragment's offsets as the file's.
- A Windows path with its drive in `by`'s output, `C:\p\calc.by:3:5`, links to that file at that
  line; the link began after the drive and looked for the file on the project's drive.

## [0.0.5]

### Added

- `by run` configurations run on Docker, SSH and WSL run targets: a basedpython runtime on the
  target says where `by` is, the project is uploaded there, and paths in the output link back to
  the project. Only Run is supported on a target, not Debug.
- *Build | Build Project*, *Build Module* and *Rebuild* run `by build` in a basedpython project,
  reported in the Build tool window with each diagnostic at its `.by` line. What `by build` writes
  is treated as generated: a banner links the `.by` it came from, and the first edit asks first.
- *Run with Coverage* for `by run` and test configurations, through `by run --coverage`, shown in
  the gutter, the Project view and the Coverage tool window.
- A *basedpython Console* tool window that runs `by repl` an input at a time: Enter runs a
  complete input or continues an incomplete one indented, completion knows the session's names,
  *Interrupt* raises `KeyboardInterrupt`, and Alt+Shift+E sends a `.by` selection or line to it.
  *Run with basedpython Console*, under a `by run` configuration's *Modify options*, runs the
  module there and leaves the console open on its names. Run Anything runs `by run`, `by run
  pytest`, `by check`, `by build` and `by repl` (Shift to debug), completing subcommands, modules
  and tests.
- Test runs read `by`'s TeamCity reporter: a failure shows pytest's whole report at its `.by`
  lines, a failed `==` its expected and actual with a diff link, and each test its captured output.
  *Rerun Failed Tests* and *Rerun Automatically* are in the run window, Ctrl+Shift+R in a test runs
  it as a test rather than with `by run`, a directory in the Project view runs every test file
  under it, and a file's suite is named after the `.by` file.
- Refactorings in `.by` files, with `by`'s reason shown when it refuses: *Move* (F6) on a top-level
  function, class or variable moves it to another module, creating it if needed; *Pull Members
  Up*, *Push Members Down* and *Extract Superclass*; *Change Signature* (Ctrl+F6) for parameters
  (add, remove, reorder, rename, how each is passed, its default, the value calls pass), name,
  return type and annotations; *Introduce Parameter* (Ctrl+Alt+P) and *Introduce Field*
  (Ctrl+Alt+F). Editing a def, class or parameter name in place offers to rename its uses, and
  editing a def's parameters in place offers *Change Signature* for its calls.
- *Override Methods* (Ctrl+O) and *Implement Methods* (Ctrl+I) in a `.by` class, *Go to Test* and
  *Go to Test Subject* (Ctrl+Shift+T) with *Create New Test* where `by` says the test goes, and
  *Method Hierarchy* (Ctrl+Shift+H) from the topmost declaration of a member down to every
  override. *Copy Reference* copies the dotted name of what the caret's name declares or refers
  to, `shapes.base.Circle.area`, and of a module or package in the Project view.
- Usage, inheritor, override and implementation counts above each `.by` declaration, in the
  *Usages* and *Inheritors* code vision groups, listing what they count when clicked, and the code
  author above each declaration. The gutter's subclassed and overridden icons name the classes in
  their tooltips.
- Typing assistance in `.by` files: the colon of an `else`, `elif`, `except`, `finally` or `case`
  moves it out to the statement it continues; `(` after a method's name writes `self` or `cls`;
  Enter in an empty docstring writes a stub (in PyCharm's *Docstring format* where the Python
  plugin is installed); Enter in the middle of a header's expression wraps it in parentheses
  instead of adding a backslash; a brace in an f-string or t-string is paired; prefixed and triple
  quotes are closed as they are typed; text pasted into a string literal is escaped for it.
- Editing actions in `.by` files: *Complete Current Statement* (Ctrl+Shift+Enter), *Join Lines*
  the way the code means, *Move Element Left/Right* (Ctrl+Alt+Shift+Left/Right) for arguments,
  parameters and elements, *Unwrap/Remove* (Ctrl+Shift+Delete), *Next/Previous Method*, *Move
  Caret to Code Block Start/End*, method separators and *Fill Paragraph*.
- Imports and completion: *Add unambiguous imports on the fly* and *Insert imports on paste* on
  the *Auto Import* page apply to `.by` files; *Import a name with* on the basedpython settings
  page chooses `from module import name` or `import module`; *Suggest importable names* under
  *Code Completion | basedpython* switches off offering names the file does not import yet; and
  smart completion (Ctrl+Shift+Space) offers what fits the type the position expects.
- basedpython is on *Settings | Editor | Inspections*, each of `by`'s rules an inspection under
  *basedpython | by rules* whose switch and severity are sent to `by`, and on *Settings | Editor |
  Inlay Hints*, with an option for each kind of hint `by` computes.
- A *Scope ends* inlay hint, on by default, puts a dimmed line naming a block's header after its
  last line (functions and classes get none); clicking it goes to the header. *Highlight on Caret
  Movement | Current scope* marks the block the caret is in, and focus mode dims all but the
  definition the caret is in.
- The colour page lists every semantic token `by` sends under a key of its own (calls,
  declarations, docstrings, `self` and `cls`, builtins, dunders, keyword arguments, annotations,
  locals, modules), with a *Semantic highlighting* checkbox that gives each parameter and local a
  rainbow colour of its own. An f-string's or t-string's prefix, braces, field code, conversion
  and format spec are coloured apart, and its braces match.
- Unreachable code is drawn in each token's own colour, faded, under *Unreachable code* keys on the
  colour page. It needs a `by` that sends its unreachable token modifier.
- `api.lock` support: a *Before Commit* option, *Check api.lock is up to date*, on by default,
  stops a commit whose `api.lock` is stale and offers to regenerate it, and an open `api.lock`
  shows `by`'s stale-api-lock warning with a *Regenerate api.lock* fix. *Generate api.lock* and
  the diff ask `by`'s language server, so unsaved edits count.
- Merging: *Resolve Simple Conflicts* in the merge window resolves what `by` can, a `.by` diff can
  *Ignore imports and formatting*, and the *Before Commit* option *Reconcile imports of merged
  files* fixes the imports of files both sides of a merge, cherry-pick or rebase changed. *Tools |
  Set Up Git Merge Integration*, also offered in the New Project wizard and to a git project
  without it, has git merge python files and `api.lock` with `by merge-driver`.
- The terminal starts in a basedpython project with its `by` and `buff` on `PATH` (their venv
  activated), and completes `by` command lines. Git commands the IDE runs get the same `PATH`, so
  a pre-commit or prek hook that calls `by` works from the commit dialog.
- Under `bpd`: debugger settings for *Stop every thread at a stop no breakpoint decides*
  (*Debugger*), how much of a value is read (*Debugger | Data Views | basedpython*) and *Step and
  stop only in the program's own code*, on by default (*Debugger | Stepping*); exception
  breakpoints for one class, its name completed, with *On raise*, *On termination* and *Ignore
  library files*, each showing whether `bpd` could arm it; and a line breakpoint's *Suspend*
  setting, *All* holding every thread where every breakpoint held only the thread that hit it.
- In a `.by` debug session, the value tooltip, *Evaluate Expression* and *Quick Evaluate* start
  from the whole expression at the caret, `a.b[c].d` rather than `d`; the debug console has a
  prompt that evaluates basedpython in the selected frame; and *Jump to Type Source* opens the
  class a variable is an instance of.
- In a `.by` debug session, *Evaluate Expression* and the Variables view's evaluate-or-watch field
  are basedpython editors, highlighted as code where they were plain text, and complete from the
  debugger where it offers completion (debugpy does; bpd does not yet). Picking a completion after
  a dot keeps the dot: `sys.vers` completed to `sysversion_info` in the plain-text field.
- With their plugins installed: the *Endpoints* tool window lists a basedpython project's FastAPI
  and Django routes, the IDE's MCP server offers agents `by`'s transpile, rule explanations, tests,
  whole-project check and entry points, the Copyright plugin writes its notice in `.by` files, and
  Grazie checks the grammar of `.by` comments and docstrings.

### Changed

- **The minimum IDE is build 263.7307**, the latest 2026.3 EAP, where it was 263.5153. Only the
  latest build is supported: older EAPs stop at "EAP Build Expired" on start. The plugin now compiles
  and tests against IU-263.7307.44.
- Bundles `by` and `buff` from basedpython 0.0.1b2 and `bpd` from basedpython-debugger 0.0.1a3.
  Much of this release asks `by` for its answer; with an older `by`, a feature says `by` needs
  updating rather than doing nothing.
- Indentation in `.by` files follows the code: Enter after `return` leaves the suite, inside
  brackets it aligns or hangs, and *Auto-Indent Lines* works. Lines pasted at the start of a line
  keep their shape as a block. Ctrl+/ comments a line at its indent with `# `.

- Folding comes from `by`'s ranges with real placeholder text, and *Fold by default* applies:
  imports, docstrings and method bodies under the platform's options, long strings, long
  collections, comment runs and type annotations under a basedpython section of *Code Folding*.
  `# region` is left to custom folding, so *Custom Folding* navigates to it.

- Breadcrumbs show the classes, functions and control clauses the caret is in, and sticky lines
  pin classes, functions and `with` statements, as for `.py`, instead of every document symbol.
  basedpython is listed on the *Breadcrumbs* and *Sticky Lines* pages.
- *Rename* (Shift+F6) renames every occurrence in place as the name is typed, or in the dialog
  with Preview when *Specify refactoring options* says so, where only the occurrence at the caret
  changed. *Introduce Variable* and *Introduce Constant* let you choose the expression and name it
  in place, and an extracted function is renamed in place at its call.
- *Find Usages* names the target as the class or function it is, placed in what declares it,
  groups usages by the class or function they are in and by what they do (import, `isinstance`,
  type hint, superclass list, read, write), and no longer lists the declaration as its own usage.
- *Type Info* (Ctrl+Shift+P) chooses among the expressions around the caret, each with its type,
  shown as `by`'s highlighted pretty type. *Surround With* offers statement surrounders for whole
  statements and expression surrounders only for an expression.
- *Reformat Code* on a selection formats only the statements it covers, through `buff`. The *buff*
  tab of *Code Style* shows the line length, indent, quote style and line endings `buff` resolves
  for the open file and where they come from, and a `.by` editor's right margin and indent follow
  them, instead of options nothing read.
- The *Structure* view and *File Structure* popup have the *Alphabetical* sorter, *Show Fields*
  and *Show Inherited*. *Go to Class* and *Go to Symbol* show where a symbol is declared,
  `shapes.base.Circle`, and match `Shape.desc`. *Go to Super* on a class lists its whole method
  resolution order, not only its direct bases.
- Alt+Enter lists each kind of `by`'s code actions as an intention of its own under *Settings |
  Editor | Intentions | basedpython*, with a description, an example and a switch, including the
  new *Put elements on separate lines* and *Put elements on one line*.
- Postfix templates come from `by` alone, switched with *Postfix templates* under *Code Completion
  | basedpython*, where the plugin's own provider listed a second `.for`. `by` follows *Insert
  parentheses automatically when applicable*.
- A `by run` configuration is edited in the fragments editor, with before-launch tasks, *Allow
  multiple instances*, `.env` files, *Redirect input from* and *Emulate terminal in output console*.
- Spellchecking checks a `.by` identifier only where it is defined, not at every use. A string is
  injected only where `by` says a `# language=` comment marks it, and a regular expression's error

  is reported once.
- A line breakpoint can be set only on a line holding code, as in `.py`; one on a blank line used
  to move to the next `def` and stop at import time.
- `by`'s Information diagnostics are drawn with a blue wave and untagged hints with a grey dotted
  line, as PyCharm draws ty's, under *Diagnostics* keys on the colour page.
- basedpython stays out of a plain Python project: *Inspect Code* runs `by`'s diagnostics only
  where `by` serves the project, and the basedpython, Tasks and Environment tool windows appear
  only in a basedpython project.
- The `.py` setting is labelled *Apply to .py files*. A `.py` it applies to also gets scope ends,
  current scope, sticky lines and unreachable-code fading.
- In IntelliJ IDEA, basedpython is in the *New Project* language list once, not also as a
  generator, and the new project gets a module.

### Fixed

- Under debugpy, a `.by` breakpoint never stopped; it now does, and the stack and stepping leave
  out `by run`'s runner frames.
- Under `bpd`, `input()` failed with `EOFError`, and *Evaluate Expression*'s code fragment mode
  answered `SyntaxError` for a statement such as `y = 7`. A frame at line 0 shows as at no line
  instead of *Unknown source*.
- A `.by` debug run that finished ended with exit code 137; it now ends with the program's own.
- A breakpoint that logs a message, the stack trace and an expression logs all three, where any
  expression made it a log point that dropped the rest. A `.by` log point has its *Log:* box and
  Ctrl+Alt+F8 in every IDE.
- Completion inside an f-string's or t-string's replacement field offered nothing.
- A language injected with Alt+Enter into a dedented triple-quoted string gets the text the
  program holds, not everything between the quotes.
- *Move Statement* keeps the lines between two statements in place, and right after an edit waits
  for `by` rather than doing nothing.
- A variable named `out` was coloured as the variance keyword.
- After the servers restart or crash, the old server's hints, code vision and gutter icons no
  longer stay until the next edit.

## [0.0.4]

### Added

- `bpd`, basedpython's debugger, is bundled beside `by` and `buff`, with the agents it loads into a
  debuggee, so debugging a `.by` program needs nothing installed. Windows arm64 goes without it:
  basedpython-debugger publishes no build for it, and there the installed `bpd` is looked for as
  before.

## [0.0.3]

### Fixed

- The `by` and `buff` a per-platform build carries are used: an installed plugin never found its
  own directory, so it never looked in `bin/`, and a project with neither on `PATH` nor in its
  environment said the binary was not found although the plugin held both.
- *Configure…* on the missing-binary banner opens Settings on the basedpython page rather than on
  Editor | Color Scheme | basedpython, and so do the outdated-`by` notification, the
  binary-not-configured inspection's fix, the log's notification and the welcome notification,
  which all asked for the page by a name or an id where the platform looks for a display name.

## [0.0.2]

### Added

- basedpython language registration with `.by` file type, icon, and lexer-driven syntax
  highlighting (Python 3.10+ plus `final`, `override`, `abstract`, `static`, `protocol`,
  `let`, `newtype`, `public`, `private`, `data class`, `frozen data class`, `enum class`,
  `?.`, `??`). Commenter, brace matcher, and quote handler for `.by` files.
- `by` and `buff` LSP integration with capability scoping (formatting/lint/code-actions
  routed to `buff`; completion/navigation/rename to `by`).
- Automatic `.venv` binary discovery with `PATH` fallback and manual override;
  `basedpython.RestartLsp` action; missing-binary notification group.
- Project-level persistent settings (`basedpython.xml`): `by`/`buff` paths, extra args,
  per-server enable toggles, target Python version.
- Run configuration type with `by run`, `by build`, and `by check` factories, plus
  context-aware producers on `.by` files; configurable working dir, extra args,
  `--min-version`, and env vars.
- Running a `def main` with required parameters **asks for them** instead of failing on
  argparse's `the following arguments are required` — a form generated from the signature (file
  chooser for a `Path`, checkbox for a `bool`, docstring as the description, values validated
  against the annotation), opened as the run starts however it was started, and cancelling it
  just doesn't run. Only asked when the run could not otherwise start; answers are remembered per
  module and seeded into the next context configuration, and stored as the run configuration's
  *Program arguments*. **Run with Arguments…** in the gutter opens the same form to change them,
  and a run that fails on the argparse error anyway gets a console link to it.
- Tools menu group with six `by`/`buff` actions: Transpile, Reverse Transpile,
  Generate api.lock, Check Project, Clean Caches, Explain Rule. Transpile actions also in
  editor and project-view popups.
- Settings page (*Languages & Frameworks → basedpython*) and an optional status bar
  widget surfacing real-time `by` / `buff` LSP state.
- Color settings page; file templates (Empty, Class, Data Class, Protocol) under
  *New → basedpython File*; live templates `cdef`, `dcl`, `fdcl`, `ecl`, `proto`, `ovr`,
  `nt`, `let`.
- Semantic highlighting annotator (no LSP needed): built-in names, `self`/`cls`,
  decorators, type names, declarations, parameters, keyword args, string escapes,
  f-string interpolation.
- Structure view, breadcrumbs, and code folding, from the server rather than from the
  plugin: the platform's LSP client builds all three out of `textDocument/documentSymbol`
  and `textDocument/foldingRange`, which the `by` descriptor leaves enabled.
- Surround-with descriptors and postfix templates (`.if`, `.for`, `.while`, `.not`,
  `.return`/`.ret`, `.print`, `.len`, `.var`, `.none`, `.notnone`, `.else`); added live
  templates for the main guard (`main`), async def (`adef`), match/case (`match`), enum
  (`enum`), pytest test and fixture (`test`, `fix`), property (`prop`), data-class field
  (`field`), try/except (`try`), with (`with`), and comprehension (`compr`).
- Inspections: mutable default argument, binary-not-configured (quick-fix to settings);
  spellchecking for comments/strings/identifiers; TODO/FIXME indexing.
- Log points for `.by` files. Hover the gutter between two line numbers and click — or press
  `Ctrl+Alt+F8` — to add a breakpoint that logs an expression instead of stopping, and type
  the expression in the field that opens in the gap. Enter commits, Escape abandons, and one
  that is never filled in removes itself rather than leaving an icon that does nothing.
  In IntelliJ IDEA this is the IDE's own feature, whose modules are bundled with its Java
  plugin and built on the JVM debugger; PyCharm has none of it, so an equivalent ships here
  and the two never both run.
  Ctrl+Z takes a log point back, including the one the `print` quick fix leaves — undo used
  to restore the deleted call and keep the log point, logging the value twice.
  During a debug session the output reaches the run console the same way a `print` would.
- Breakpoint expression fields (*Condition*, *Evaluate and log*, Evaluate Expression) are
  basedpython editors rather than plain text boxes, with highlighting and `by` behind them.
- "`print()` call can be replaced with a log point" inspection, the counterpart of
  Kotlin's `println` one. The quick fix deletes the call and leaves a log point in the gap
  it occupied. Offered only where a log point says the same thing — not for `print()`, not
  for `file=` / `sep=` / `end=` / `flush=`, and not where the following line belongs to an
  outer block, since that is the line the log point binds to.
- Push-to-hint, with a setting for each kind of hint `by` computes: variable types, lambda
  parameter types, call type arguments, type argument names, numeric promotions, revealed
  types, inferred raises, call argument names, implicit parameters, implicit self, implicit
  arguments, inferred override, variance, reification, and a catch-all for anything a newer
  `by` adds. Each is *never*, *always*, or *while the push key is held*, so the hints you
  want at a glance and the ones you want only when asking are configured apart. A kind set
  to never is switched off in the server, which then never infers it. Hold the key
  (`Ctrl+Alt` by default, any modifier under *Settings → basedpython → Inlay hints*) and
  the push hints appear; let go and they are gone. They appear the instant the key goes
  down: the hints are already fetched and drawn as the key comes into it, not requested
  from `by` on the press.
- A column of `=` stays a column once hints are drawn into it. A hint costs exactly what its
  text would cost as source, which is right everywhere except in a block whose lines line up:
  `a = [1, 2]` infers `list[int]`, so eleven columns of hint go into five of padding and the
  `=` column is gone. Narrowing the hint into the padding cannot get it back — five columns
  of room against eleven of hint is still six out, and the line that would have to move
  (`basdf = 1`) has no hint to narrow. So the whole block moves together: the hint gives back
  the room it can, and the lines without one are padded out to meet it. `by` says which lines
  are a block — siblings in one suite, no blank line between them, already sharing an `=`
  column — and the plugin decides the widths, because only it knows which hints are on screen.
  The padding is not the test: `a = 1 + 1` / `b = True or False` share a column because the
  names are one character each, and it is a column to a reader either way. Nothing to
  configure: with no hints drawn the block reads exactly as written, so letting the push key
  up puts your source back rather than leaving it padded for hints that are gone.
- Intentions: add return type, convert to/from `data class`, wrap null-safe, explain
  anonymous named tuple, explain rule.
- `buff` format-on-save and import optimizer; code style settings page
  (line length, quote style).
- Transpilation views: side-by-side `.py` diff, go-to-generated, api.lock diff, in-place
  `.by` ↔ `.py` conversion.
- **New Project → basedpython** wizard; `pyproject.toml` `[tool.ruff]`/buff config
  completion; `out/` excluded from indexing.
- `pyproject.toml` is given its own icon: the TOML icon with the Python logo in a notched
  bottom-right corner, so a project's manifest is not one of four identical blue T's beside
  `ruff.toml`, `uv.toml` and `.pyprojectx.toml`.
- i18n message bundle, unit tests (lexer, file type), and `sinceBuild`/`untilBuild`
  compatibility range.
- Go to Symbol for `.by` files, which is the platform's LSP client asking `by` for
  `workspace/symbol`, and Go to Related between `.by` and its generated `.py` in `out/`,
  which is this plugin's.
- Gutter run icons on `if __name__ == "__main__":` / top-level `main()`, and a `by test`
  run configuration.
- Quick Documentation (Ctrl+Q) and External Documentation for basedpython keywords,
  modifiers, and `?.` / `??`; **basedpython Syntax Quick Reference** action.
- Settings: per-kind inlay-hint modes and LSP trace level (off/messages/verbose).
- Smart editing: Enter auto-indents after `:` block headers; Backspace dedents by a full
  indent step in leading whitespace.
- Environment UX: editor banner when `by` is missing (Install with uv / Configure), and a
  **uv sync** action; reusable binary-version helper.
- Run ergonomics: clickable `.by`/`out/*.py` paths in run consoles, a before-run
  `by build` task, and run-config path-macro expansion.
- Move Statement Up/Down (Ctrl+Shift+Up/Down) that respects indentation blocks.
- Local refactorings for `.by`, driven from the selection and computed here rather than asked of
  the server: **Extract Variable**, **Introduce Constant**, **Inline Variable**, and **Extract
  Method** — the last inserting into the nearest enclosing `def`, de-indenting the body and
  re-indenting it at its new depth.
- **Download prebuilt binaries**: fetches the `by` and `buff` for this OS and CPU into
  `~/.basedpython/bin` and points the settings at them, for a machine with no toolchain and no
  wish to build one.
- **Explain Transpilation** on a `.by` file or selection: what the transpiler did to it and why,
  answered by the server over `by/explainTranspilation`.
- **Toggle basedpython Watch Mode** (*Tools | basedpython*): a debounced background `by build`
  after each `.by` is saved, per project, so rapid saves coalesce into one build.
- **Export / Import Settings**: the project's `BasedPythonSettings` written to a `.xml` and read
  back, so a working configuration can move between machines and projects.
- **Debug .by (pdb)** action: builds, then runs the generated `.py` under `python -m pdb`
  in an interactive console (frames are clickable).
- Source-mapped debugging for `by run` configurations: breakpoints in `.by` files, stepping,
  frames and variables reported against `.by` sources. Built on the platform's Debug Adapter
  Protocol client, with two backends behind one setting — see the `bpd` entry below for the
  default. Under the `debugpy` backend, `by run`'s own `_by_sourcemap.py` is handed to pydevd
  with `setPydevdSourceMap`, so the line translation happens in the debuggee, and `debugpy`
  has to be in the interpreter `by run` uses (`uv add --dev debugpy`). See
  [docs/debugging.md](docs/debugging.md).
- **`bpd` drives a `.by` debug session by default**, with `debugpy` kept as the other choice in
  *Settings | basedpython*. `bpd` is PEP 669 native — a line with no breakpoint on it is
  `DISABLE`d the first time it is seen — it reads `_by_sourcemap.py` itself and substitutes
  locations inside its own agent rather than through pydevd's generated-code support, and it
  verifies the digest of both files before mapping anything, where the `debugpy` path maps a line
  whether or not the pair still matches. It is also the only backend that answers `bpd/facts`,
  which is what the data-flow analysis is seeded from. `debugpy` stays reachable because it needs
  no extra binary and because a bug in one backend should not leave `.by` undebuggable.
  The two are not the same shape underneath: `debugpy`'s adapter lives inside the debuggee and the
  IDE dials in, so that is an `attach`; `bpd` *is* the interpreter `by run` starts, so that is a
  real `launch` of `_by_runner.py` relative to bpd's own working directory — the temp tree
  `by run` transpiled into, which the IDE cannot name because it never chose it. A missing `bpd`
  is refused while the launch arguments are built, and does not silently fall back to `debugpy`.
  The backend is stored as a string rather than as the enum, so a settings file written by a newer
  plugin falls back to the default instead of failing to load.
- Custom `bpd` events reach the IDE: `ByDapClient` declares `@JsonNotification` handlers, which
  lsp4j binds by reflecting over the client's runtime class, so an event body arrives as a
  `JsonObject` with nothing discarded for want of a field. `debugpy` answers `unknown command`
  and is unaffected. Two lifecycle steps are taken back from the platform along the same seam: a
  refused start now reports what the adapter said instead of escaping a coroutine into the log as
  an unhandled exception, and a `stopped` event for the thread already on screen is applied rather
  than queued — which is what DAP prescribes after `restartFrame` and `goto`, and what left the
  highlight where the code no longer was.
- Data-flow inlays over a stopped program: with a session suspended, `by` decides which branches
  the stop settles and what value a name will hold below it, seeded from the readings `bpd` proves
  for the names in scope (`bpd/facts` in, `by/dataFlowAt` out). A decided condition and a decided
  value are drawn in the margin under their own attributes keys, so a scheme can tell one from the
  other. A kind the pass does not know is dropped rather than guessed at, so an older plugin
  against a newer server draws what it understands and skips the rest.
- **Hot reload** replaces a `.by` — and a plain `.py` — in the running program without restarting
  it, through the platform's own hot-swap toolbar and button. `by` re-stages the file into the tree
  the program runs out of and `bpd` takes the list with the source map moving in the same message,
  so the debugger never has to transpile anything. Offered on `bpd` sessions only: `bpd/replaceCode`
  is bpd's own request, there is no capability flag on the wire to believe for a custom request, and
  a `debugpy` session would otherwise raise a button whose only possible answer is that the adapter
  does not know it. Both kinds of file take one route, because `by run` copies every module into that
  temp tree, a `.by` transpiled and a `.py` copied — a `.py` is as much *not* the file on disk as a
  `.by` is. Changed documents are saved first: the platform's collector tracks documents and a
  replacement is made from files, so without that, pressing the button with an unsaved editor asked
  for a replacement with the content already there, got back `applied`, and told the user the
  process matched their screen when it did not. Refusals are a balloon tracked through
  `HotSwapStatusNotificationManager`, so the next hot swap clears them; the console keeps the
  account of what an applied replacement actually changed.
- Test tree nodes navigate to their `.by` source, and a test class is its own node in the
  tree rather than being flattened into the file.
- Test configurations can be debugged, with breakpoints in `.by` test files.
- Run and check configurations, and the gutter run icon, are offered on the plain `.py` files
  this plugin owns (see *Settings | basedpython*, and PyCharm keeps `.py` by default).
  `by run pkg.script` starts `pkg/script.py` from where it was written. A `.py` beside a `.by`
  of the same module name is skipped, since `by run` would start the transpiled one; and a bare
  `def main(…)` in a `.py` gets no icon and no argument form, because reading a top-level `main`
  as the program's command line is a basedpython transform and a `.py` runs as written.
- Breakpoints and log points can be set in a basedpython project's plain `.py` files, and hit.
  They need no source map — `by run` transpiles only `.by`, so a `.py` module is loaded from
  where it was written — but two things had to change: the line breakpoint type now claims a
  `.py` whenever this plugin owns the file type (in PyCharm the Python plugin keeps it unless
  *Settings | basedpython* says otherwise, and only one type ever claims a line, so no
  "choose a breakpoint type" popup appears), and a run's working directory is now put on
  `PYTHONPATH`. That last one fixes a plain run too: `by run` makes its temp tree
  `sys.path[0]`, so a project mixing `helper.py` with `main.by` used to die on
  `ImportError: No module named 'helper'` while `by` type-checked the same import happily.
- **Reset Frame** works under the bpd backend, on **any** frame in the stack. `restartFrame`
  is a DAP request bpd implements and advertises, and the platform's DAP client never wires
  it to the IDE action, so it was grey no matter what; `ByRestartFrameHandler` bridges the
  two. It is not the JVM action of the same name — Python cannot pop a frame, so bpd either
  runs the frame again where it stands, with the locals a fresh call would not have bound
  put back to unbound, or forces it to return and runs the caller's line again so the
  interpreter builds a frame that has never run. A frame below the top is reached by forcing
  the frames above it out, innermost first; they are gone rather than suspended. Which of
  those a request gets, and every refusal, is bpd's to decide and to report. Offered on what
  the adapter advertises, so it is grey under debugpy, which does not implement the request.
- Exception breakpoints for `.by` programs (*Breakpoints | basedpython Exceptions*), with
  On raise / On termination.
- *basedpython Tests* tool window: the project's tests as `by run pytest --collect-only`
  finds them, grouped by directory, file, class, function and parametrized case, with
  Run / Debug on any node, Jump to Source on double-click, and collection errors shown
  in place. Offered only to basedpython projects; collects on first open and on Refresh.
- The test view collects tests written in `.py` as well as `.by`: `by run pytest` only ever
  sees the transpiled `.by` tree, so a second plain `pytest --collect-only` runs in the
  project and the two are combined. A `.py` test runs as `python -m pytest` in the project,
  where its `pyproject.toml` and `conftest.py` apply.
- Test nodes show the state of the last run — not run, running, passed, failed, skipped —
  from any run, with a parent showing the worst of its children. The tree also collects at
  project open and re-collects a couple of seconds after the project's sources change, so
  it keeps itself in step without pressing Refresh.
- Filter the test view by state (funnel on its toolbar): show only failed tests, only
  skipped, only what has not run yet. The toolbar says when something is hidden.
- *Settings | Languages & Frameworks | basedpython | Modules*: the parts a project is built from,
  created, changed and removed. A *module* is what uv calls a workspace member — its own directory
  and `pyproject.toml`, sharing the project's lock file and environment, importable by its
  siblings — and the page lists each one with its type, path, version, required Python, and the
  siblings that depend on it. *New module* scaffolds it and lists it in the workspace in one uv
  command, so a project that is not a workspace yet becomes one by getting its first module;
  editing one changes its metadata and ticks or unticks which siblings depend on it; removing one
  stops every dependent declaring it before it stops being listed, and deleting its files is a
  separate checkbox that is off by default. The dialog shows the `uv init` it is about to run.
- Renaming a module renames everything it is called: the import package under `src/`, the directory,
  `[project] name`, the workspace `members` entry, every sibling that declares it, and the `import`
  statements in code. That last one is asked of the `by` server before anything moves, through the
  protocol's own `workspace/willRenameFiles` — which the server gained for this. The Name field is
  editable only when the running `by` advertises it; an older one gets the field disabled with the
  reason, rather than a rename that leaves every import naming a module that is gone.
- The plugin edits `pyproject.toml` itself for exactly two things uv has no command for — taking a
  `members` entry back out, and setting a project's own version, description or `requires-python`.
  Those edits rewrite the lines in question and leave the rest of the file alone: comments, array
  formatting and line endings all survive.
- *basedpython Environment* tool window: which environment this project runs in, what is
  installed in it, and the one thing to press when something is wrong. It answers what an
  interpreter dropdown does not — whether there *is* an environment, whether it matches what the
  project declares, and what to do about it — with a banner naming the single problem and a
  *Set Up* button that installs the environment manager, creates the environment and syncs it, as
  far as this project needs. A healthy project gets no banner at all. Add and remove dependencies,
  upgrade past the lock file's pins, and pick the Python version, with installed and downloadable
  versions offered together.
- Dependencies in that window are a tree grouped by where they are declared — the main list,
  optional extras, and named groups such as `dev` — with each requirement's own dependencies
  beneath it. A flat package list answers "what is installed" and nothing else: it cannot say
  which of forty rows the project actually asked for, or which are test-only, and both change
  what you do next. The grouping also makes the operations exact rather than approximate.
  *Remove* is offered only on a requirement the project declares — never on one pulled in by
  another package, which no tool can remove — and it removes it from the list it is declared in,
  with a selection spanning groups becoming one command per group. *Add* goes into whichever
  group is selected, and a group that does not exist yet can be typed and will be created.
- The tree is what the project resolves to; the installed list is what the machine has. Where
  they disagree, the row says so: a package the environment does not have is greyed, one
  installed at a version other than the lock's is called out. That is drift shown on the row it
  happens on, rather than only asserted in a banner.
- A workspace's environment tree is headed by its projects — the root, each member, and every
  path dependency — each holding its own lists, instead of one `dependencies` heading per
  manifest told apart by a grey suffix. A path dependency such as `folder/foo` is a project of
  its own rather than only a row under whatever pulled it in, and its lists are shown read-only,
  since uv cannot edit a non-member's manifest from the workspace. A directory that
  `[tool.uv.workspace]` lists in `members` and also in `exclude` is marked *excluded*, because
  that is why it is not a member.
- Rows say where a package comes from — *workspace*, *editable*, *path* (a built copy, whose
  edits are not seen until it is reinstalled), *git*, *archive* — and each list carries a count and,
  when anything under it is at the wrong version, how many, so a collapsed list still shows where
  the drift is. The header names the environment the way the project does (`.venv`) beside an
  *in sync* / *out of sync* chip, and speed search finds a package by its name rather than landing
  on every heading above it first.
- The environment window shows what is happening while it happens. Adding, syncing, upgrading or
  removing puts a spinner on each package as it is worked on, with what it is doing beside it —
  *downloading…*, *installing…*, *removing…* — and the header names the package currently being
  fetched and how big it is. The state is read from the tool's own output, which reports each
  download as it starts and again as it finishes even when piped rather than attached to a terminal,
  so several concurrent downloads each spin on their own row. A package already in the cache is
  never downloaded and so never spins, which is honest: it really is instantaneous. Removals are
  marked before the command runs, since the tool says nothing per package while uninstalling.
- The `dev` group is shown even when it is empty, as the main list already was. Both are places a
  project *has* rather than lists it happens to have filled, so removing the last entry should leave
  a heading to add to rather than making the group vanish and need conjuring back by typing its name
  into a dialog. Every other group is still dropped when empty, where an empty heading is only noise.
- Pre-releases are visible in *Add Package* rather than implied. A package index reports its newest
  *stable* release as "latest", so a project whose real work happens in alphas — `basedpython`
  itself, whose only stable is an ancient `0.0.0` beneath eight `0.0.1aN` — was described as if none
  of its actual releases existed. The summary now names the newest pre-release when it is newer than
  the index's latest, and the version list marks each pre-release as one. They were always in the
  dropdown; nothing said what they were, and nothing said one existed before you opened it. Both
  halves are shown deliberately: a resolver will not choose a pre-release on its own, so `latest` is
  still what you get by default, and pinning is the only way to the alpha.
- *Add Package* has a results list under the field, instead of an editor completion popup. Typing
  filters the package catalogue and the list is repopulated in place, so it no longer blinks on
  every keystroke; Up/Down move through it from the field and Enter or a double-click picks a name.
  This is the shape PyCharm's own package dialog uses, and adopting it retires a run of defects that
  all came from the completion machinery's defaults rather than from anything specific to packages:
  the autopopup does not fire unless the provider overrides `acceptChar`; its matchers accept
  subsequences (`ba` matching `b-aws-dynamodb-backup`) and, in `PlainPrefixMatcher`'s one-argument
  form, substrings (the `ba` in `backup`); and a lookup assumes the answer for a short prefix
  contains the answer for a longer one, which a capped query over 872,009 names cannot promise —
  forcing a restart per keystroke fixed the results and produced the blinking.
- *Add Package* searches the package catalogue as you type, and gained a **version
  picker**. The list is honest about what it contains: a release the maintainer withdrew is marked
  *yanked* with their reason, and one whose `requires_python` this environment does not satisfy is
  marked with what it needs. Neither is filtered out — a version missing from a list with no
  explanation is a worse outcome than one that says why picking it is a bad idea. Picking a version
  pins it, preserving any extras already ticked; the two pickers edit different parts of the same
  requirement and do not undo each other.
- Judging that needed PEP 440 — sorting versions as text puts `1.9` above `1.10`, and a real
  `requires_python` like urllib3's `>=2.7, !=3.0.*, !=3.1.*, <4` cannot be evaluated by any amount
  of string handling. Versions, pre-releases, epochs and the specifier operators are implemented and
  tested against specifiers taken from PyPI itself.
- *Add Package* now knows what is in the index. Typing a name shows what the package is and its
  newest version, and its declared extras appear as checkboxes that write themselves into the
  requirement — so `httpx[http2]` is something you can discover instead of something you have to
  already know, which previously meant reading the project's own documentation. The field is still
  free text and still takes anything the tool accepts, and everything about it works with the index
  unreachable, the catalogue not yet downloaded, or the package private.
- That data is cached on disk under `~/.basedpython/cache`, keyed by the index it came from so a
  private mirror and the public PyPI never share one. Two lifetimes, because the two things age
  differently: the package catalogue weekly, per-package metadata daily. Nothing is fetched until
  Add Package is opened — a user gesture — and never on project open.
- The catalogue is 872,009 names, so it is streamed out of the index rather than parsed into memory,
  stored as a sorted file, and searched in place with a binary search over byte offsets. Holding it
  as a list would be roughly 40 MB of heap, permanently, for data only read while a dialog is open.
- Adding or removing a dependency now leaves `pyproject.toml` in step with what actually happened
  to it. These commands are separate processes that read the file off disk and rewrite it, knowing
  nothing about the editor showing it, which left a gap on both sides: unsaved editor changes were
  silently overwritten, because uv read the old file and wrote it back; and afterwards the IDE went
  on displaying the stale content until something else happened to make it look again. Unsaved
  changes to the manifests are now flushed before a command runs, and the files re-read once it is
  done — including one it created, such as a first `uv.lock`. The environment directory is
  deliberately left alone: it is thousands of files after a sync, and nothing here reads it through
  the IDE's virtual file system.
- The *Python version* button carries the version it is on — `Python 3.12` — rather than an icon.
  Nothing in the platform's icon set means "Python interpreter" without depending on the Python
  plugin, and the version is more use than any glyph: the button says what you are running and
  offers to change it in the same place. Its popup also opens at the button now, instead of at the
  bottom of the tool window.
- *Refresh* is gone from the environment toolbar, and what is left is named *Re-read*. Sitting
  beside *Sync*, it was a coin flip: both were named after refreshing and both wore a circular
  arrow, while one installs packages and takes minutes and the other re-reads state and takes no
  time. The view already re-reads itself on open, whenever a manifest changes, and after every
  operation, so the button was mostly there to be mistaken for the other one; it keeps its place in
  the right-click and ⋮ menus for what the view cannot see — something installed straight into the
  environment behind the manifests' back.
- Reading that tree never writes to the project. `uv tree` re-locks and writes `uv.lock` unless
  told not to, so the plugin always asks for the frozen one — otherwise opening a project would
  create a lock file, and every save of `pyproject.toml` would rewrite it. A project with no lock
  has nothing resolved to show, and falls back to the flat installed list, which is the right
  answer rather than an error.
- That window reads the environment's Python version from its own `pyvenv.cfg` rather than by
  running the interpreter, so it still reports what an environment was built on when its
  interpreter is broken — a Homebrew upgrade, or a project copied between machines — which is
  when it is most worth knowing. An environment whose interpreter is gone is reported as no
  environment rather than as a healthy one.
- uv is the only backend today, and the code is shaped so that is a fact about the list rather
  than about the design: `env.manager.EnvBackend` decides which projects a manager claims, where
  it puts the environment, what argv each operation becomes, and how to read its own output, so a
  conda or pixi backend is one object added to `EnvBackends.ALL` and nothing else. What each
  command uv is given actually is, and what its output parses to, is checked against a real uv by
  a live test rather than argued about.
- uv installs itself when it is missing, from its release binary into the plugin's own
  `~/.basedpython/bin` — not by piping its install script into a shell. Nothing outside that
  directory is touched. An already-installed uv is also found in `~/.local/bin` and
  `~/.cargo/bin`, which is what fixes "uv is installed but the IDE cannot find it": an IDE started
  from a launcher inherits the session's `PATH`, not a login shell's.
- Installing or syncing from anywhere in the plugin now restarts the language servers and
  re-evaluates the editor banners afterwards. Both the *Install with uv* banner and the *uv sync*
  action used to spawn uv themselves and do neither, which is how a successful install could leave
  the editor still insisting `by` was missing.
- Nothing in any of this runs on its own. Reading the environment starts no process unless there
  is one to ask about, and creating, syncing, adding or downloading only ever happens from a
  click — the same rule that has always kept `uv run` out of automatic binary resolution.
- *basedpython Tasks* tool window: the repository's own checks, listed where they can be run —
  the built-in npm view, for the task runners a Python project uses. Reads
  `.pre-commit-config.yaml` (hooks under the repo they come from), `lefthook.yml` and its
  variants (each git hook with its commands, scripts and jobs), and `[tool.pyprojectx.aliases]`
  in `pyproject.toml`. Double-click runs a row as a run configuration, so it appears in the run
  combo with Rerun and can be edited or saved; the row then carries how it went, and a group
  turns red when anything under it failed. *All files* is on by default, since a hook run with
  nothing staged would otherwise inspect nothing and report success. `.pre-commit-config.yaml`
  runs under `prek` when that is the only one of the two installed, `pre-commit` otherwise, and
  pyprojectx aliases run through the `./pw` wrapper checked into the repository.
- Finding those tasks starts no process — it is a fixed list of file names read at the project
  root — so the list follows the configuration as it is edited, and the tool window appears when a
  project grows its first hook config. A hook that declares `stages: [pre-push]` is run with its
  stage rather than skipped silently by the default one; a lefthook `scripts:` entry says in the
  row that it runs its whole git hook, because `lefthook run` has no flag that selects a script.
- *View Collection Output* in the test tool window's ⋮ menu: the exact commands, exit codes
  and output of the last collection, for when the view disagrees with pytest run by hand.
  A collection stopped by `by run`'s type check now says so, with the diagnostic count.
- Test gutter icons follow that collection: a function pytest does not collect no longer
  offers to run — including a `def test_…` in a file pytest never collects, such as
  `main.by` — one it collects under a different naming convention now does, and the
  tooltip counts what the icon would run ("Run 2 collected cases"). Opening a `.by` file
  collects once in the background if nothing has yet, so the icons correct themselves
  without opening the tool window. The old `test_…` / `Test…` behaviour remains wherever
  the collection cannot answer: while that first collection runs, after one that errored,
  and in files written or edited since.
- Bundled distributions: `-PbundledBinariesDir=<dir> -PbundledPlatform=<slug>` packs `by` and
  `buff` into `<plugin>/bin`, and a *Bundled with plugin* environment source runs them — an install
  that needs no venv, no `PATH` and no download for the toolchain to work. One artifact per
  platform (the binaries are ~200 MB each), six in all including `windows-arm64`, built by the
  *Bundled distributions* GitHub workflow from the basedpython release assets. Each is a separate
  Marketplace version gated to its OS and CPU (`<depends>` on `com.intellij.modules.os.*` /
  `com.intellij.modules.arch.*`, which Marketplace has routed on since 2026.1), so an IDE is
  offered only the build it can run. Belt and braces for a direct download: `bin/platform.txt`
  records the target, and binaries that cannot run here are skipped during resolution rather than
  exec'd. The plain `buildPlugin` is unchanged and ships no binaries.
- Type Info (`Ctrl+Shift+P`) works in `.by` files. The caret's name gets the type `by` infers for
  it, pressed again the full hover — the signature and docstring. The action is driven by whichever
  `ExpressionTypeProvider` is registered for the caret's language, and with none for basedpython it
  was simply dead. `by` has no dedicated "provide type" request — nothing in its custom surface
  (`by/transpile`, `by/transpileForBuild`, `by/explainRule`, `by/explainTranspilation`,
  `by/dataFlowAt`, and the `ty.printDebugInformation` / `ty.runManageCommand` commands) answers
  one — so the answer comes from `textDocument/hover`, whose payload the server builds type-first.
- Multiline strings show their trim margin. basedpython strips the indentation a triple-quoted
  string's lines share, the way Java strips a text block's, and a vertical line now marks the
  column it strips to — so the content of the literal is something you can read off the screen
  instead of work out. The margin is the least-indented line, and the line carrying the closing
  quotes counts even though it holds nothing else: move it and the whole literal's content
  changes, which is exactly the edit that was invisible before. Blank lines never pull it left.
  The rule runs beside the text and stops where closing quotes on a line of their own begin —
  they stand at the column it marks, so it points at them rather than down past them — and it
  is measured as the document changes, not when the daemon next gets round to the file, so it
  never lags a keystroke or leaves the previous column behind on the lines above.
  A docstring with text on its opening line (`"""Summary.`) keeps that line outside the margin —
  it starts after the quotes and has no indentation to lose — and a literal whose lines share no
  indentation is left unmarked, since nothing comes off it. It is drawn where the editor draws
  its own indent guide for that column and in that guide's colour: a string's lines are an
  indented run like any other, so the platform already rules a guide down them — on the interior
  lines only — and the margin continues it across the first and last rather than standing a
  couple of pixels off it or changing colour halfway down. Restyle it under *Settings | Editor |
  Color Scheme | basedpython | Multiline string trim margin*.
- Block keywords pair up in `.by` files. With the caret on `if`, its `elif`s and `else` highlight
  with it; likewise `try`/`except`/`else`/`finally`, a loop and its `else`, and `match` with its
  `case`s. A `def` highlights with the `return`s and `raise`s that leave it, and a loop with its
  `break`s and `continue`s — what a braced language shows as its exit points, including when the
  branch is written on one line (`if x: return 1`). Each binds to the block that owns it, so a
  nested `def` keeps its own `return`s and a `break` in a loop's `else` goes with the loop outside
  it. `Ctrl+Shift+M` (*Move Caret to Matching Brace*) now jumps between the head keyword and
  the end of the statement's last branch, which is new for an indentation-delimited language —
  PyCharm registers no code block support for Python at all. Chains follow the grammar, so two
  adjacent `if`s stay two statements, a `try` after an `else` is its own, and an `else` in a
  conditional expression or a keyword inside a string or comment is not a clause. Nothing here can
  come from the server: LSP has no paired-keyword request, and `textDocument/documentHighlight` —
  which is about occurrences of a symbol — answers `null` at every keyword position in `by`.
- *Tools | basedpython | Dump Inlay Hint Record* — and a check that runs whenever the daemon
  finishes — for a hint drawn more times than it should be. Each pass records what it collected,
  which run of the collector collected it and where it sat in `by`'s reply; the audit reads that
  against the inlays the editor is actually showing and says which of the three possible causes it
  was: the collector ran twice in one pass, `by` sent the hint twice, or the platform is holding an
  inlay the pass never handed it. The check writes to `idea.log` only when something is doubled, and
  only once per set of findings; the action dumps the whole record — findings, everything collected,
  everything drawn — to the log and the clipboard whether or not anything is wrong, which is how a
  doubling that is on screen *now* gets written down before the next keystroke repairs it.
- Three more kinds of inlay hint, for the ones a newer `by` computes about basedpython-ui: the
  observables a composable reads while composing (` reads count, items`), a parameter the runtime
  cannot compare and so has to recompose on (`unstable `), and what a `derived(...)` depends on
  (` depends on name, email`). Each is its own row under *Settings | basedpython | Inlay hints*,
  never / always / on the push key like the fourteen before them, and *never* still goes out as an
  `initializationOptions.inlayHints.*` switch, so a hint nobody will draw is one `by` does not
  infer. A `by` that does not send them costs nothing: the settings are three rows nothing fills.
- **Language injection** — a fragment of another language written inside a `.by` string is now read
  as that language: html gets html highlighting, completion, and error checking; sql gets sql's; and
  so on for whatever the IDE has support for. Three markers work, and only the first is one an
  editor could have found on its own:

  ```by
  # language=html

  page = "<div>hi</div>"

  def render(source: Annotated[str, "language=html"]) -> None: ...

  render("<b>bold</b>")                     # html, because of the parameter it is handed to

  def render_twice(source: str) -> None:
      render(source)

  render_twice("<i>italic</i>")             # html, one call further out

  ```

  Which string and which language is `by`'s answer to `by/injections`, because it is a question
  about the program rather than about the text — the annotation may be in another module, reached
  through a function that only passes the value along, and only the resolved project knows. The
  plugin's half is the part the protocol cannot carry: `.by` files now have a string-literal PSI
  element, which is what the platform needs to inject *anything* into a file, and an escaper that
  decodes the literal, so the injected document is the string the program holds rather than the way
  it is spelled — `"<a href=\"/\">"` is edited as `<a href="/">`, and edits inside it are written
  back with the escapes put in again.

  A triple-quoted string is injected as the text it *stands for*. basedpython strips the incidental
  indentation the way java strips a text block's, so the fragment is what survives that — the html
  reads, highlights and shades without the indent, instead of one indent deep inside a block of
  shading running to the left margin.

  f-strings and byte strings are never injected into (their braces are code; bytes are not text), a
  fragment written as several adjacent literals is one injected document, and a `language=` id this
  IDE has no support for leaves an ordinary string rather than reporting anything. Turn it off with
  *Settings | basedpython | by server capabilities | Language injection*.

  Needs a `by` carrying the two server-side halves: the dedent-aware ranges, and leaving the
  `string` semantic token off a literal it has reported as an injection. Without the second, the
  fragment is injected and then painted over — the platform draws an LSP semantic token at severity
  11 and the injected language's own colours at severity 6, so the html was there and invisible.
- A *basedpython Recompositions* tool window, for the question a basedpython-ui program is usually
  being debugged over: why did that composable run again. The runtime keeps a bounded record of why
  every scope ran, what every state write did and what every frame cost; bpd reads it at every stop
  (`bpd/recompositions`), and the window lists it frame by frame — each run with its origin, its
  cost and its key, and under it every reason the runtime wrote down, as a sentence:
  `count 0 → 2, set at counter.by:14` for a state write (with `posted from thread N` when it came
  from another thread and `nothing depends on it` when no reader was notified), `step 1 → 2` or
  `step: a Draft is unstable, never compared` for an argument, `total 1 → 2 because …` for a
  derived, and created, inline, invalidated, uncommitted, recovery and dirty as themselves (a key
  change is `created` on the new scope plus the old key under the parent's `disposed`). A write
  that made nothing run is listed under its frame, which is the one worth seeing — judged within
  the frame, so a write whose run has not happened yet shows; errors and refused writes are marked. Double-click or *Jump to Source* opens the write site of a state cause
  or the composable's definition, *Jump to Call Site* where the parent called it; both open the `.by`
  place, and the row's tooltip carries the generated one beside it, with the map's own account of why
  a line kept its generated place when it has one (`the transpiler emitted this line and no line of
  counter.by is behind it`) — read by its tag, and, its type being `#[non_exhaustive]`, a tag from a
  newer bpd written out as itself rather than costing the location it is about. *Watch* asks bpd to
  send every record as it happens (`bpd/watchRecompositions`, arriving as `bpd/recomposition` events
  the plugin names in `bpd/understands` so bpd does not narrate them on the console as well), put on
  screen at most every 100 ms, touching only the frames a burst changed; *Refresh* reads the ring
  again while stopped; *Clear* forgets what is shown; typing is a speed search. Records are kept
  across stops and forgotten when the session ends; a pull is merged into what a watch appended
  rather than added to it — the pull is the truth for every frame it carries, and what was held
  survives only in older frames — and the window holds at most 8192, letting the oldest go and
  saying so. The watch is sent before the program has run a line and again at a stop and after a
  pull until bpd confirms it; a refusal of the watch is a notification and the toggle's description,
  never the window's state. What bpd's stream dropped because the program outran the debugger
  (`dropped_before`) is a row where it happened and part of the missing total. bpd's alone, decided
  from the backend; a program that has not imported `basedpython_ui.runtime`, or runs it with
  `trace=False`, is refused in one sentence that the window shows and the log records once — never
  an error dialog — and a pull that gets no answer says so (`bpd did not answer within 2 s`) rather
  than "nothing has run". Every body is read field by field, and a record or cause a newer bpd has
  grown costs that record and is counted at the bottom of the tree rather than hidden
  (`debug.recompose.ByRecompositions`, `ByRecompositionTree`, `ByRecompositionSession`,
  `ByRecompositionPanel`).
- While stopped under bpd, the definition line of every basedpython-ui composable that ran in the
  latest frame carries `ran ×N · <the first reason>` in the margin past the end of the line — the
  same painted-not-inlaid label the data-flow verdicts use, so nothing reflows — and the labels go
  when the program resumes (`debug.recompose.ByRecompositionPass`).
- *Settings | basedpython | Debugger | Show why basedpython-ui composables ran*, beside the data-flow
  switch and on by default: it costs one round trip per stop, and only a program with a compose
  runtime has anything to answer. Off, no request is sent and nothing is drawn — a session recorded
  while it was on included: the labels already on screen come down the moment the setting is
  applied, and the next stop asks nothing.
- A fourth kind of inlay hint about basedpython-ui, for what a newer `by` computes at a state write:
  the composables the write re-runs (` invalidates Counter, Total`, or ` invalidates nothing`). Its
  own row under *Settings | basedpython | Inlay hints*, never / always / on the push key like the
  seventeen before it, and *never* still goes out as an `initializationOptions.inlayHints.*` switch
  (`inferredInvalidations`), so a hint nobody will draw is one `by` does not infer. A `by` that does
  not send it costs nothing: one row nothing fills.

### Fixed

- A workspace edit from `buff` carrying snippet edits is no longer a `ClassCastException` waiting to
  happen: on 2026.3 lsp4j's `TextDocumentEdit.edits` is a list of `Either<TextEdit,
  SnippetTextEdit>`, which a plugin compiled against 262 read as plain `TextEdit`s — invisible to the
  Plugin Verifier, which cannot see generic types. A document edit that carries a snippet edit is
  now not applied at all, rather than applied with snippet grammar written into the file.
- A hot reload bpd failed while answering says bpd's sentence in the "not reloaded" notification,
  rather than that the adapter did not answer.
- *Optimize Imports* no longer freezes the IDE while `buff` works: the edit is asked for before the
  platform's write action on the EDT rather than inside it, and Cancel cancels the request. Cleanup
  edits (optimize imports, fix all on save and on commit) are dropped rather than applied when the
  document changed after they were asked for — `buff` now stamps each edit with the document
  version it was computed against. The commit-time fixes run as a suspending commit check and save
  only the files they rewrote.
- *Show Transpiled Python* keeps one diff current in place while it is open and stops watching the
  source when it is closed; it used to open a new diff window on every refresh, and keep opening
  them after the first was closed.
- *Convert .by → .py* / *.py → .by* ask before replacing an existing file, write through the VFS,
  and are undone in one step.
- Cancel stops the `by` / `buff` command an action is running. *Diff api.lock* reads the regenerated
  lockfile from `by generate-api-file --stdout`, so it no longer leaves a new `api.lock` behind or
  restores the old one behind open editors.
- New projects get a `pyproject.toml` that uv and `buff` accept (`[dependency-groups]`,
  `[tool.ruff.lint]`, no build backend for an application) and a `src/main.by` `buff format`
  leaves alone.
- *Explain Rule* works for every diagnostic that names its rule, `by`'s kebab-case codes included:
  it is a fix on the diagnostic, carrying the code the server sent.
- A project stops costing a directory listing and a `pyproject.toml` read on every file created
  anywhere, and its `.py` files are retyped when editing `pyproject.toml`, adding or removing a
  marker, or importing settings changes whether it is basedpython.
- The log tool window holds only the latest 2000 lines of server output until it is opened, and its
  console is disposed with the project. `pyproject.toml` completion offers each `buff` table only
  its own keys.
- Projects that never chose follow the IDE-wide *Enable by / buff* defaults. The LSP trace level,
  minimum Python version and module facet settings, none of which reached anything, are gone.
- Debugging a `.by` program on 2026.3 no longer ends in an `AbstractMethodError` the first time an
  adapter sends `invalidated`. 263 gave `DapEventConsumer` an `invalidated` method, and the consumer
  that publishes source maps wrapped the platform's with Kotlin's `by delegate`, which writes
  forwarders only for the methods the interface had when it was compiled — against 262, so on 263
  the class simply had no `invalidated`. Marketplace's verifier rejected 0.0.1 on IU-263.4732.28 and
  PY-263.4732.31 for it. The wrapper is now a proxy that forwards whatever the running IDE's
  interface declares and intercepts only `initialized`, so the next method the platform adds costs
  nothing.
- A uv workspace no longer shows one `dependencies` heading per module with nothing to tell them
  apart, and *Add* / *Remove* no longer act on the wrong manifest. `uv tree` emits a root per list
  per workspace member, so a project with modules has a `dependencies` for each of them and can have
  a `dev` for each of them; reading only the root's `kind` collapsed them into headings that looked
  identical and — the part that was not cosmetic — compared *equal*, so a removal under a member was
  sent as a removal from the root's list. `uv remove` without `--package` then edits the root's
  `pyproject.toml` and exits 0, having removed the root's copy of the name or nothing at all
  (verified against uv 0.12.7 both ways). A dependency list is now addressed by module *and* target:
  each heading names its module, *Add* has a module of its own and re-offers that module's lists
  when it changes, the confirmation says which manifest is being edited, and a selection spanning
  two modules' `dev` groups is two commands. The module is read from uv's own `members` array and
  the `dependency_groups` / `optional_dependencies` back-links on each member's entry, and is left
  unset for a project that is not a workspace, so a single-package project produces exactly the
  commands it always did.
- Opening a `.by` file no longer arms a timer that restarts the daemon for nothing. The rendered-docs
  refresher looks again shortly after a file opens, because `by` cannot answer a document request
  until the client's `textDocument/didOpen` has landed and completion of that is not observable. Its
  own comment said this was for "a file opened *while a server was already running*" — the code armed
  it for every file that opened, server or not. With no server there is nothing to have told about
  the file, so the re-check cannot turn up a docstring, and the `FileContentUtilCore.reparseFiles` it
  leads to is a write action that fires PSI change events and makes the daemon discard whatever it is
  computing. The platform says as much when it catches one: *"PSI/document/model changes are not
  allowed during highlighting, because it leads to the daemon unnecessary restarts."* The condition
  is now in the code as well as in the comment.

  This is also what made `ByStringMarginPassTest` flaky — the timer went off inside whichever test
  happened to be highlighting a `.by` file. Measured, with the Gradle build cache disabled so every
  run really executes: 4 failures in 6 runs before, 0 in 15 after. Its reuse assertion also compared
  *every* highlighter in the editor rather than the pass's own, which is not what it claims to check;
  it now compares the margin highlighters, by identity.
- A workspace whose root is *virtual* — a `pyproject.toml` holding only `[tool.uv.workspace]`, with
  no `[project]` of its own — is managed like any other. Two things about it are unlike every other
  project and both were mishandled. Its `members` array has one entry that is *not* the root, so
  counting members called it a single-package project and dropped `--package` from every command it
  issued: `uv remove idna` answered "could not be found in `project.dependencies`" and `uv add httpx`
  answered "Project is missing a `[project]` table". And its own `[dependency-groups]` arrive from
  `uv tree` with a `kind` and no `name`, because a virtual root has no distribution name to carry —
  so requiring a name dropped those lists from the tree entirely: the project's `dev` group was not
  shown empty, it was not shown. The test is now that the one member *is* the root, and a name is
  required only of a row that is drawn with one. Both checked against uv 0.12.10.
- The environment tree no longer discards the selection several hundred times during a sync. Every
  line uv prints notifies the view, and the view rebuilt itself for each one — `model.reload()` fires
  a structure change on the root, and `JTree` answers that by clearing the selection and every
  toggled path, so a row selected while 200 packages installed deselected itself as fast as uv could
  print. The rows do not change on a progress tick; only what the renderer draws on them does, so
  that path repaints and leaves the tree alone.
- A refresh can no longer rebuild the tree underneath an open dialog. The view was notified with
  `ModalityState.any()` — the one modality that runs *during* a modal dialog — while both destructive
  gestures read the tree and then block: *Remove* computes what to remove and then asks for
  confirmation, and *Add* snapshots the lists and the module and then opens a dialog. A refresh
  landing in that window left *Yes* running a command derived from a selection the window no longer
  showed.
- Expansion is restored by *which list* rather than by its name, so a member's `dependencies` and the
  root's are no longer one key — expanding one stopped re-expanding the other on every refresh.
- *Add* and *Remove* now flush and refresh the manifest they actually edit. `uv add --package sub`
  rewrites `sub/pyproject.toml`, which the backend's own managed-files list cannot name; without it
  an unsaved editor buffer for that file survived the command and the user's next save deleted what
  uv had just written. The parameter for this existed and said so; the two callers that gained
  `--package` were not passing it.
- *Add* offers a workspace's modules even before it has a lock file. With no tree to read them from
  it offered none and wrote to the root manifest with no `--package` — an error on a virtual-root
  workspace, and a dependency silently declared on the wrong project on any other.
- The Add dialog stopped offering one module's dependency group in another module. Opening it on
  `docs` in the root and switching the module combo to a member that has no `docs` left `docs` in the
  drop-down *and selected*, one *OK* away from creating a second group of that name in a second file.
- The environment tool window's ⋮ menu no longer keeps the panel alive after the panel is disposed.
  `setAdditionalGearActions` stores the group on the tool window, which outlives the content inside
  it, and the group holds actions that hold the panel, its project and its service. It is now cleared
  with the panel.
- Two tooltips and one notification no longer render `''` where an apostrophe belongs — *Upgrade
  All*'s description, *Open pyproject.toml*'s, and the "by binary not found" notification's body.
  `BundleBase.format` runs `MessageFormat` only when arguments are passed *and* the value contains a
  `{`, so the doubling that correctly escapes an apostrophe in a pattern is two quote marks on
  screen in a value that has neither. Nothing throws and no placeholder is left showing, which is
  why it survived; the test now sweeps every value for the shape rather than checking the keys.
- A module that depends on a sibling kept that sibling in the list that declares it. The edge from
  an extra's synthetic node back to its own package has to be dropped — `sub[cli]` depends on
  `click` and on `sub`, and following it nests the whole main tree under every extra — but it was
  being dropped by removing *every* edge that landed on a root, which in a workspace is also how a
  sibling dependency looks. Now it is that one edge, found through the member back-links.
- The `Log:` box has corners again. All four were square, because an `EditorTextField` paints its
  background as a *rectangle* and the one inside the box covered the rounded fill corner for corner
  — measured in a running PyCharm, not argued about. The expression editor now sits inside a padding
  panel, IntelliJ IDEA's own `empty(8, 12, 8, 8)`, so the fill is never painted over; the corner is
  IDEA's 12px rather than 8; and the box keeps `empty(4, 0)` between itself and the lines above and
  below it, so its shadow is no longer flush against the next line of code.
- The `Log:` caption turns yellow while the box has focus, `#ED820E` in a light theme and `#F2C55C`
  in a dark one — IntelliJ IDEA's own `LogpointLabel.focusedForeground`, read off
  `intellij.debugger.logpoints.frontend.jar`. It was grey in both states.
- A file no longer shows two carets while its `Log:` box has the keyboard. `EditorImpl.focusGained`
  activates the editor's caret and `focusLost` only stops the *blink* — it never passivates — so the
  file went on painting a caret wherever it was left, beside the one in the box. The file does not
  even count as unfocused: the box is a component inlay, so it lives inside the editor's own
  component and `EditorImpl.isEditorOwningFocus` says yes for it. The box now hides the file's caret
  while it holds focus and puts back exactly what it took.
- **Add Logging Breakpoint…** from the gutter menu produces a log point with a `Log:` box. The
  platform's own action adds an ordinary breakpoint and *then* turns logging on and suspending off,
  setting no property of this plugin's, so what came out logged instead of stopping and showed
  nothing at all. A `.by` breakpoint is now recognised as a log point either by this plugin's own
  flag or by behaving like one — not suspending, logging, not temporary, whole-line — which is
  IntelliJ IDEA's own `canBeLogpoint` rule restated in public API.
- A log point added from the gutter can be taken back with <kbd>Ctrl+Z</kbd>, in every IDE. Nothing
  on that route runs inside a command — neither the platform's *Add Logging Breakpoint…* nor
  IntelliJ IDEA's click in the gutter gap — so there was no undo step to join and the log point
  stayed. One is opened instead, named *Add Log Point*, and the two-step gutter gesture is joined
  into it. Log points restored from `workspace.xml` at startup are still not undo steps, told apart
  by whether the file's document is loaded at all — which also stops every `.by` file holding a
  breakpoint being read into memory while the project opens.
- Typing `main` in a `.by` file reaches `by`'s own completion again. The bundled `main` live
  template was offered in every basedpython file, and a live template whose key is exactly what has
  been typed is *preselected* over everything else whatever its relevance — so `main` + Enter took
  the template. Taking it was wrong twice over: basedpython generates the `if __name__ ==
  "__main__"` guard from `def main`, and a hand-written one stops it, which turns off the generated
  argument parser, the `def main(` gutter run icon and the argument form. The template is now
  `.py` only, through a `BASED_PYTHON_PY` context that sits under `BASED_PYTHON` — a `.py` this
  plugin owns is run by the interpreter exactly as written, so there the guard does have to be
  typed. The other eighteen templates name only `BASED_PYTHON` and are offered in both.
- Diagnostics appear at all on 2026.3, where every one of them threw `NoSuchMethodError:
  'java.lang.String org.eclipse.lsp4j.Diagnostic.getMessage()'` out of
  `ByDiagnosticsSupport.getTooltip` and left the file unannotated. LSP 3.18 lets a diagnostic
  message be a `MarkupContent` and lsp4j followed: `Diagnostic.getMessage()` returns
  `Either<String, MarkupContent>` on 263 where 262 returned `String`, read off
  `intellij.libraries.eclipse.lsp4j.jar` and `eclipse.lsp4j.jar` in each IDE rather than guessed.
  The tooltip is built from `LspDiagnosticsSupport.getMessage` now, which keeps its `String`
  signature on both builds and is where the platform absorbs the change — on 263 by way of
  `Lsp4jUtilKt.getMessageIfStringOrEmpty`, and `by` sends plain strings, so nothing is lost to the
  markup side. Every other lsp4j and platform reference the plugin compiles, 75 and 1290 of them,
  resolves identically against both builds: this was the only one.
- The `print` quick fix leaves a log point on 2026.3 instead of eating the line. Taking it there
  deleted the call and then threw `NoSuchMethodError:
  'XLineBreakpointAdditionalInfo$Builder.setLogExpressionIfEnabled(java.lang.String)'` out of
  `ReplaceWithLogpointFix.applyFix` — the document edit already done, no log point, and an
  *Unhandled exception in EDT* dialog. The builder's one interesting setter changed parameter type
  between the two builds this plugin declares: `String` on 262, which the platform rebuilds as a
  plain-text expression, and `XExpression` on 263, which it keeps. Both read off
  `intellij.platform.debugger.jar` in each IDE rather than guessed. It is asked for by parameter
  type at runtime now, and the expression is passed the way that build wants it — measured by
  running the compiled shim against PY-262.10717's and IU-263.4302's own jars, which take the
  `String` and the `XExpression` respectively. A test asks the class file the same question, so the
  next such change is a failing build rather than a quick fix that swallows a line of code.
- The `Log:` box lines up with the code it logs. It was drawn against the gutter whatever the
  indentation of the statement below it, so a log point inside a function sat under the `def` of the
  line above and read as belonging to it. A block inlay is painted at the left edge of the text
  whatever offset it is anchored to — `BlockInlayImpl.getPosition` returns the content component's
  left inset — so the box now sits in a holder that puts it at `offsetToXY(firstNonWhitespace).x` of
  the line it logs, which is the geometry IntelliJ IDEA's own `XLogpointInlayLayoutManager` uses,
  including its 200px floor for the case where the indentation leaves no room. The indentation is
  measured every time the box is laid out rather than remembered, so re-indenting the line takes the
  box with it.
- The bundled live templates expand. All nineteen of them — `dcl`, `cdef`, `main` and the rest —
  loaded, appeared in *Settings | Editor | Live Templates*, and expanded nowhere. A template's
  `<context>` names the context by the id the `liveTemplateContext` extension point declares, which
  is `BASED_PYTHON`; every template instead named `basedpython`, which is the string passed to the
  context type's constructor and which the platform reads as the *presentable name*, not the id. So
  `TemplateContext.isEnabled` found no own value for `BASED_PYTHON`, fell through to the base
  context, and read the `OTHER` the same block sets to `false` — enabled in no context at all. It
  looked healthy from every direction except the editor, which is why it went unnoticed: the
  templates are listed, tickable, and editable in settings whichever id they carry. A test now
  expands every bundled template in a `.by` file, and asserts one does not expand in a `.txt`.
- Inlay hints are no longer sometimes drawn twice (`def f() → 1 → 1:`). The inlay pass flattens the
  file and pushes every element through *one* collector with
  `JobLauncher.invokeConcurrentlyUnderProgress` — a chunk per pool thread — so the flag saying "the
  server has already been asked for this file" was being read and written from several threads with
  no synchronisation. Two threads getting past it both asked `by` and both added the whole file's
  hints; the sink keeps a list per offset and `InlineInlayRenderer` draws that list end to end, so
  every hint in the file came out twice. The flag is now an `AtomicBoolean` claimed with
  compare-and-set. It looked like the platform misbehaving because it is intermittent and the next
  pass silently repairs it, which is also why it now leaves a record — see *Dump Inlay Hint Record*.
- A diagnostic's tooltip reads as the message it is. `by` writes every type and symbol it names in
  markdown code spans, and the platform hands the message to the tooltip unchanged — where it is
  read as HTML. So ``Object of type `<class 'int'>` is not callable`` arrived as *Object of type
  `` `` is not callable*: the backticks shown verbatim, the type itself swallowed by the HTML parser
  as an unknown tag. The tooltip is now escaped and its code spans marked up as code. The message
  itself is untouched — that is the plain-text side (Problems view, error stripe, *Copy problem
  description*), where a backtick is just how a type is quoted. Pairing the backticks cannot be
  exact, because nothing escapes the ones that come out of the code being checked and
  ``Type `Literal["`"]` is not assignable to `str` `` really is ambiguous. Three rules bound what
  that can cost: a run of backticks matches a run of the same length, a span never crosses a line,
  and a closer that would leave a `"` open is passed over for the next one — which recovers that
  exact case. Nothing is ever dropped or rewritten, so the worst outcome is a fragment styled as
  prose that should have been code. The same rendering reaches the docstring in Type Info
  (`Ctrl+Shift+P`), the `by explain rule` balloons, and `buff`'s diagnostics, which quote names the
  same way.
- Django templates get the `by` language server. `.html`/`.htm`/`.txt`/`.xml`/`.django`/`.dj`
  under a `templates/` directory are now handed to it, so tag and filter completion,
  `{{ book. }}` off a model's own fields, go-to-definition on `{% extends %}` / `{% url %}` /
  `{% block %}` and template diagnostics work in the editor. Only in a project with a
  basedpython marker — `.html` is far too common to claim outright.
- A debug session that cannot start now reports itself as a notification with an
  **Install debugpy** action (`uv add --dev debugpy` in a uv project, otherwise
  `pip install` into the interpreter that reported the failure), instead of an
  "Unhandled exception" error box. The program is no longer left to run to completion
  after Debug has already failed.
- Traceback frames in run consoles navigate to the line they name. `by run` rewrites
  tracebacks onto `.by` sources, but the console filter only understood `file.by:12:5`
  and not CPython's `File "…", line 12`, so every frame opened at line 1. pytest failure
  lines now resolve to the `.by` file they were transpiled from, too.
- "Explain Rule" works for `by`'s own rules. It invoked `by explain <code>`, but `explain`
  is a command group, so every checker-owned rule (as opposed to a `buff` lint code) failed
  with `unrecognized subcommand` and reported "no explanation". It has since stopped spawning
  the CLI at all and asks the running server over `by/explainRule` / `buff/explainRule`.
- Breakpoints land on the statement rather than on the transpiler's prologue for it. A
  `.by` line that becomes several generated lines now pins to the last, not the first, so
  a breakpoint in a function with a mutable default argument stops with the argument bound
  to its real value instead of an internal `<object object at 0x…>` sentinel.
- Program output appears as it is produced. `by run` feeds its Python child through a pipe,
  which CPython block-buffers, so output only arrived when the program exited — useless
  while stepping.
- Stop actually stops a run. `by run` is a launcher that spawns the interpreter and waits,
  and a soft kill reached neither, leaving an orphaned debuggee holding its port; runs are
  killed as a process tree now.
- A debug session no longer hangs after the program finishes. `debugpy.listen()` spawns an
  adapter subprocess that outlives the debuggee and inherited its stdout pipe, so the IDE
  never saw EOF and the run stayed "running" until stopped by hand.
- Stray `ptvsd` / `debugpy` text no longer appears in front of program output. Those are
  the adapter's own DAP output events, echoed into a console that already shows the real
  process output.
- A debug session whose source map is unusable now says why. Two `.by` files with the
  same module path (`main.by` beside `src/main.by`) are transpiled to one generated file
  and the second wins, so the first never runs and no breakpoint in it binds; the warning
  used to blame a missing `_by_sourcemap.py` and suggest updating `by`, which was wrong on
  both counts.
- The test runner no longer risks `NoSuchClassError` on 2026.2. The SM test runner
  (`SMTRunnerConsoleProperties`, `OutputToGeneralTestEventsConverter`, `SMTestLocator`)
  left the core platform there and ships as a bundled plugin the plugin did not declare;
  it is now an optional dependency, so 2026.1 — where those classes are still in the
  platform — keeps loading too.
- The `by` version check no longer reports every up-to-date install as outdated. Its
  floor was `0.1.0` while basedpython is at `0.0.1a9`, so any `by` that reported a real
  version would have been flagged forever; it was quiet only because the binary answers
  `by unknown`.
- Running tests no longer executes the suite twice. The console was built by calling
  `startProcess()` a second time, which spawned a second `by run pytest`; every test showed
  up twice in the tree and Stop killed only one of the two processes.
- Postfix templates no longer offer themselves part way through an ellipsis. Typing the third
  dot of `...` put `print`, `len`, `if` and the rest in the completion popup, and accepting one
  produced `print(bool()..)`. `PostfixLiveTemplate` deletes the dot that triggered it before asking
  whether a template applies, so what it asked about was `bool()..` — and the backwards scan for the
  expression walks over dots, so it read that as the expression `bool()..` and every template said
  yes. No basedpython expression ends in a dot, so a dot still in front of the caret now means there
  is nothing there to apply a template to.

### Changed

- The plugin compiles and tests against a pinned build, the floor (IU-263.5153.20), instead of
  whatever `263.+` resolved to that day. The dynamic version moved under every checkout at once
  when 263.5701.9 reached the snapshot repository: that build takes `intellij.platform.vcs` — the
  commit workflow's API, which the before-commit cleanup implements — out of the core classloader,
  so it is on the compile classpath only when named, and nothing here compiled. The module is now
  named in the build and in `plugin.xml`; its classes' public API is identical (`javap`) in both
  builds. `verifyPlugin` checks the floor as well as the newest 263 snapshot, so the oldest
  build `sinceBuild` admits is verified too, and `-PplatformVersion=<build>` compiles and
  tests against any other. The Plugin Verifier cannot see a module leave the core — it finds no
  problem with the commit classes on 263.5701.9 with or without the `plugin.xml` dependency — so
  they were loaded in a 263.5701.9 sandbox instead: they resolve, from the module's own classloader.
- **The minimum IDE is 2026.3, build 263.5153** (`sinceBuild` 263.5153), where it said 262. Between
  IU-263.4732.28 and IU-263.5153.20 the platform's Debug Adapter Protocol client was rewritten rather
  than evolved: its protocol moved from lsp4j's `org.eclipse.lsp4j.debug` to
  `com.jetbrains.dap.protocol` (kotlinx.serialization, suspend functions), `DapCommandProcessor` and
  `CommandScope` became `DapSessionExecutor` and `DapSessionContext`, `DapClient` and
  `DapEventConsumer` became registered observers, thread and frame ids became value classes, and the
  descriptor's `debugAdapterServerClass` and `createClient` hooks are gone. None of the old classes
  exist on 263.5153 and none of the new ones on 262, so no one build of the debugger links against
  both: against 263.5153 the 262-compiled plugin had 70 unresolved references, every one of them in
  `debug`. The plugin now compiles against the 263 snapshot and the debugger is ported to the new
  client — custom requests (`setPydevdSourceMap`, `bpd/facts`, `bpd/replaceCode`,
  `bpd/recompositions`, …) are `RequestType`s sent through the session's endpoint, bpd's events are
  observers, bodies are read as kotlinx `JsonObject`s by one set of total accessors, and
  breakpoints, console and output are configured through the descriptor's `DapCustomization`.
  Verified live in a 2026.3 sandbox against `by` and `bpd` on python 3.14: `.by` breakpoints,
  stepping over, into and out, a raised-exception breakpoint, *Reset Frame*, data flow, and
  recompositions pulled at a stop and streamed after it.
- Three things the plugin did around the old DAP client are the platform's now, and are deleted:
  *Reset Frame* (`DapDropFrameHandler` sends `restartFrame`; bpd's refusals reach the user as its
  own notification), reporting a start the adapter refused (the platform shows the adapter's
  sentence), and applying a `stopped` for the thread already on screen instead of queueing it until
  the next Resume. The last was measured before the plugin's workaround went: *Reset Frame* on
  `main` moves the highlight to its first line at once, and Resume runs the program on.
- 262-only compatibility is gone: the log point's expression goes onto the platform's info as the
  `XExpression` it is rather than through a setter looked up by reflection, and is no longer
  restated on the breakpoint afterwards; `PATH` lookups use the platform's `findFirst` rather than a
  copy of the `findInPath` 2026.3 deprecates for removal.
- The `by` and `buff` servers are registered through the platform's `LspIntegrationProvider` /
  `ProjectWideLspClientDescriptor` / `LspClientManager` API rather than the `LspServer*` classes
  2026.3 deprecates — which were 87 of the 139 deprecated usages the Plugin Verifier reported
  against IU-263.4732.28, and are now none of the 52. Every replacement already exists in 2026.2,
  and the old classes were thin subclasses of the new ones, so nothing a user sees changes. The
  extension point is `platform.lsp.integrationProvider`; the old one only ever fed the same list.
- Log points are added by `Ctrl+Alt+F8`, the gutter menu or the `print` quick fix, and no longer
  by hovering between two line numbers. JetBrains Marketplace declined this plugin's first
  submission for using internal API, and the gutter gap was the largest single piece of it: the
  hover affordance was not this plugin's code but the platform's own inter-line breakpoint
  machinery, every part of which — `InterLineBreakpointConfigurationProvider`,
  `InterLineShiftAnimator`, `XLineBreakpointVerticalPlacement`, `XLineBreakpoint.getPlacement`,
  `supportsInterLinePlacement` — is marked `@ApiStatus.Internal`. Only the way a log point is
  *created* changed. The `Log:` field, editing, undo, persistence and debugging are untouched,
  because the field was always an ordinary block inlay through `EditorEmbeddedComponentManager`,
  which is not internal. What a log point *is* moved with it: it used to be a breakpoint the
  platform had placed between two lines, and is now one carrying this plugin's own
  `ByBreakpointProperties.isLogpoint`, which is both public and the more honest place for it —
  whether a breakpoint logs instead of stopping is a fact about the breakpoint, not about where it
  is drawn. The hover gesture is wanted back and the route to rebuilding it on public API is
  written down in `docs/internal-api.md`; nothing about it was a bad idea, it was only ever built
  on a door the platform has since closed.
- The LSP status widget and crash recovery listen through the plugin's own project topic
  (`lsp.ByLspLifecycle`) rather than the platform's `LspServerManagerListener`, which is also
  internal — and which was 62 of the 116 internal usages on its own, because the verifier counts
  every method of an interface you implement. The public replacement is `LspServerListener`,
  handed to the platform by the descriptor itself through `LspClientDescriptor.lspServerListener`;
  `serverStopped(shutdownNormally = false)` is exactly the `ShutdownUnexpectedly` state the crash
  notification used to watch for. The one visible difference is that the status light now turns
  green as a server becomes ready rather than as it begins starting, the two states having always
  been drawn the same.
- Hot reload watches for edits with a collector of this plugin's own. The platform ships one
  implementation of the public `SourceFileChangesCollector` — `SourceFileChangesCollectorImpl`, in
  an `impl` package, `@ApiStatus.Internal`, with no public factory — and borrowing it meant
  borrowing its shape: its constructor changed between 262 and 263, so it had to be built by
  reflective lookup or the plugin was a `NoSuchMethodError` on half its declared range, thrown out
  of a call that runs while the debug session starts. The interface is three methods. Writing them
  deleted more code than it added, is the same on every build, and cannot fail a session. A file
  still stops counting as changed when its content returns to what it was, which is what the
  platform's was wanted for — typing something and undoing it puts the toolbar away again.
- A "not reloaded" balloon is taken down when the next hot reload starts, as before, but by
  holding the last one rather than through `HotSwapStatusNotificationManager.trackNotification`,
  which is internal. Narrower than the platform's, which also clears balloons raised elsewhere —
  and this plugin only ever raises the one.
- Rendered docstrings are refreshed off two public signals instead of one internal one.
  `LspClientManagerListener.fileOpened` fired exactly when the client told the server about a
  file, which is exactly when an earlier empty answer became wrong; it is internal, and the public
  `LspServerListener` has no per-file callback. So the event is replaced by the two occasions it
  mattered — a server becoming ready, and a bounded re-check shortly after a file opens — and the
  pass is re-run with `FileContentUtilCore.reparseFiles` rather than
  `DocRenderManager.resetEditorToDefaultState`, whose entire package is marked internal. The
  reparse is also narrower: it leaves manually toggled blocks alone where the reset returned them
  to their default.
- A debug session that cannot start no longer asks the platform whether the user has been told.
  `DapInitializationException` and its `userVisible` flag are internal, and the flag only ever
  answered a question this plugin already knew — `userVisible` is false exactly for the
  `CustomProcessedCantRunException` its own `fail()` throws, having just put the reason on screen.
  That is now recorded directly, as `hasReportedFailure`.
- The `Log:` box draws its own rounded, shadowed border, `ShadowJava2DBorder` being internal; and
  the bundled-binaries directory is found from the plugin's own code source rather than from a
  plugin descriptor, every descriptor lookup in the platform being internal too.
- Markdown code fences no longer accept ```by```, ```byi```, ```bython``` or ```based-python``` as
  aliases for basedpython; ```basedpython``` still works, the markdown plugin falling back to the
  ID of every registered language. `AdditionalFenceLanguageSuggester` was the only way to register
  an alias — `CodeFenceLanguageAliases` is read-only — and it is internal. The optional
  `org.intellij.plugins.markdown` dependency went with it, this having been its only use. Wanted
  back if that table is ever made writable; see `docs/internal-api.md`.
- `verifyPlugin` now fails the build on internal API usage. The count is zero and this is what
  keeps it there: the Plugin Verifier reports internal usage as informational and calls the plugin
  *Compatible* regardless, so without this line the next convenient import is found by a
  Marketplace moderator weeks later instead of by the build. See `docs/internal-api.md` for what
  each usage became, and for the two features that went with them.
- `verifyPlugin` checks both ends of the declared range instead of only the bottom.
  `recommended()` asks Marketplace's release feed what to verify against, and that feed listed no
  263 build at all, so a plugin claiming 262 through 263.* was verified against IU-262.10315.69 and
  nothing else — which is how the lsp4j swap above reached a running IDE rather than a red build.
  The 263 half now comes from the snapshot repository that `defaultRepositories()` already declares
  (`263.+`, `useInstaller = false`, dynamic so that pinning cannot freeze the check at a platform
  that has moved on), and `-PverifyIde=<path>` adds a local installation on top: the public
  snapshots trail the internal nightlies by weeks — 263.3889.65-EAP-CANDIDATE still had the old
  `String getMessage()` when 263.4388 had already swapped it — so the build a 2026.3 user is
  running is often one no repository can hand a CI job. Measured both ways against PY-263.4388:
  the reverted one-liner is reported as *Invocation of unresolved method
  org.eclipse.lsp4j.Diagnostic.getMessage() : String*, the fix as compatible.
- The minimum IDE is 2026.2 (`sinceBuild` 262), where it said 261. Log points are built on
  the platform's inter-line breakpoint API — `XLineBreakpointVerticalPlacement`,
  `XLineBreakpointAdditionalInfo`, `InterLineShiftAnimator`, `InterLineBreakpointConfiguration`
  and the rest, plus `XBreakpointManager.addLineBreakpoint` / `findBreakpointsAtLine` and DAP's
  `applySuspendContext` — and every one of those arrived in 2026.2. They are compile-time
  references across eight files, so on 2026.1 the debugger and every gutter log point were a
  `NoClassDefFoundError` waiting to be touched. Marketplace's verifier reported all 28 of them
  against IU-261.27258.48; the range had been verified against 2026.1 before the log point work
  landed, and nothing re-checked it afterwards. Also fixed there: two `BasedPythonBundle` keys
  the Python version picker asks for and the bundle never had
  (`env.python.recreate.onProject`, `.onVersion`) — the only two binary incompatibilities the
  verifier found against 2026.2 itself.
- Inlay hints are drawn in the editor's own font, at the editor's own size, on the
  code's own baseline — faded onto a faint tint rather than boxed, the way VS Code draws
  them. The platform renders every LSP hint as UI-font small text inside a rounded grey
  pill, which in a language whose hints are almost all types (`: list[int]`, `:
  dict[str, int]`) reads as a foreign body wedged into the line: the glyphs don't line
  up with the code, the pill breaks the column, and a type in a hint looks nothing like
  the same type written out. There is no hook for the presentation alone, so the plugin
  now fetches `textDocument/inlayHint` itself (`lsp.inlay.ByInlayHintsProvider`) and the
  platform's own LSP rendering is switched off for `by`. Both halves of the colour
  matter: the fade alone is how the IDE already draws code that does not run, so an
  untinted hint is indistinguishable from an unused symbol on the same line
  (`unused_local: int` had the name and the hint in one grey). The tint is the smallest
  mark that separates them, and is not the platform's capsule — it is sized to the text
  box rather than the line box, barely rounded, and leaves the glyphs on the code's
  column. Colours come from a new `BASEDPYTHON_INLAY_HINT` key, themeable and set in
  both bundled schemes; a scheme that says nothing about it gets both derived from its
  own text and background, so hints read the same under any theme. Zoom, presentation
  mode and distraction-free mode carry the hints with them, which the platform's
  rendering cannot do — its font is one global checkbox for every language. The hint
  settings stay where they were, in *Settings | basedpython | Inlay hints*, since
  grown into one mode per kind — see the push-to-hint entry above.
- A hint takes exactly the room the same text takes as code, so a line that leaves an
  annotation to the hints lands character for character on one that writes it out — `a =
  A(1)` and `a: A[int] = A(1)` both render as `a: A[int] = A[int](t=1)`, ending in the
  same place. Two things were spending pixels that are not a hint's to spend: two of
  padding either side of the tint, and a width rounded up rather than to nearest. The
  editor lays a line out by accumulating fractional advances and flooring each position,
  so the same characters span 62px starting on one column and 63px on the next and there
  is no single integer that is 'the width as source' — rounding up looks right at
  whichever column it was measured at and pads every hint in the same direction
  everywhere else, which is how three hints on one line drifted against two on the next.
- Reformat and Optimize Imports on save and on commit actually apply their edits, and there is
  one row for it rather than three. A workspace edit carries its edits in `documentChanges` or in
  `changes`, and the server picks by what the client claimed to understand — the platform sets
  `WorkspaceEditCapabilities.documentChanges`, so `buff` always answered in `documentChanges`
  while this read only `changes`: always null, always an empty edit list, always a silent no-op.
  Both shapes are read now, which fixes Optimize Imports (`Ctrl+Alt+O`) along the same path.
  The plugin's own "reformat and optimize imports" row is gone from both surfaces, because
  *Reformat code* and *Optimize imports* already sit at the top of Actions on Save and among the
  commit options and both reach `buff` for the files this plugin owns. What is left is named for
  what it does rather than for the binary that does it, and is no longer restricted to `.by` —
  which files the fixes apply to is the formatter's own answer, and it serves `.py` and `.pyi`
  too. Those two settings also had checkboxes on the plugin's own settings page, so whichever
  page was applied last quietly turned the other's tick back off; Actions on Save is now the only
  place they live.
- A `by run` configuration created from a `.by` file is named after the module (`pkg.main`)
  rather than after the command (`by run pkg.main`), and basedpython run configurations use
  the basedpython icon.
- Docstrings render in the editor. With *Render documentation comments* on, a `.by` docstring is
  drawn as formatted prose in place of its source, with the gutter control to fold it back — what
  Java and Kotlin have had for their doc comments, and what PyCharm has never done for a Python
  docstring.

  All of it is the server's answer. Which string literals are docstrings is read off
  `textDocument/semanticTokens`, where `by` marks each one `string` + `documentation` as it walks
  its own AST — so `async def`, decorated defs, overload implementations, `frozen data class`,
  `enum class`, `protocol`, nested classes, and the docstring under a `let` or an annotated field
  all arrive without one of them being named anywhere in the plugin. Which symbol a docstring
  documents comes from `textDocument/documentSymbol`, whose `selectionRange` is the name. What it
  says comes from `textDocument/hover` at that name, where the docstring has already been through
  `ty_ide`'s `docstring.rs` — PEP 257 trimming, `Args:` and `:param:` into headed sections,
  doctests fenced, bare `__dunder__` escaped — and only the last step, markdown into the IDE's
  documentation HTML, happens here, through the same converter the platform's own LSP hover uses.
  A file with no `by` server has no rendered docstrings rather than a guess at them.

  What cannot come from the server is the doc-comment element itself: the rendering pass is driven
  from PSI, the LSP client has no hook into it, and `.by` has a flat PSI with no doc-comment node —
  a docstring is a string statement, not a comment. So these are fake `PsiDocCommentBase` elements
  over the server's ranges, which is what `collectDocComments`' contract allows for exactly this
  case. A multi-line docstring arrives as one token per line and is joined back into one range.

  Asking the server means waiting for it, and the rendering pass does not. `by` answers no document
  request for a file it has not been sent `textDocument/didOpen` for — *"Document … is not open in
  the session"* — and the client sends that asynchronously, off the event that opened the file,
  while the pass runs the moment the editor appears. The first look therefore finds nothing, and on
  its own that would be permanent: `DocRenderPassFactory` skips the pass entirely while the PSI
  modification count is unchanged, so an empty answer computed a moment too early is what the file
  keeps until an edit — and a stub in a library is never edited. A `LspClientManagerListener` now
  asks the platform to run the pass again the instant the client tells the server about the file,
  which is exactly when that answer became wrong.

  Finding a docstring again by its range — which is what pressing the gutter control does — asks the
  question afresh rather than trusting that the pass already did, and what it remembers is kept
  against the file rather than against a `PsiFile` the platform is free to drop and rebuild. An item
  can outlive the answer that produced it, and a docstring whose control does nothing when pressed
  is the shape that takes.

  The one docstring the protocol cannot answer for is a module's: it documents the file, and hover
  needs a name. That one is rendered as text — escaped, paragraphs kept, nothing interpreted —
  because a raw docstring is not markdown, and reading one as markdown does not degrade so much as
  invent: `>>> int('0b100', base=0)` is three levels of blockquote to a markdown parser, and comes
  out as nested vertical rules with the `>>>` eaten.
- Docstrings render in `by`'s own stubs too, which needed the IDE's LSP client to be worked around
  rather than configured. `by` answers no document request for a file it has not been sent
  `textDocument/didOpen` for, and the platform's client declines to send one for anything outside a
  module content root — `LspClientImpl.isSupportedFile` asks `ProjectFileIndex.isInContent`, which
  is *content*, not *project*. A typeshed stub is a library file: `isInLibrary` is true, which is
  what Reader Mode asks, and `isInContent` is false, which is what the client asks. So every request
  about a stub came back empty, no docstrings were found in one, and goto-definition landed you
  somewhere the server would say nothing about. The protocol has no such restriction and neither
  does `by`, so the `didOpen` is now sent from here for exactly those files, once per file per
  server. Measured in a running IDE: a stub that produced no rendered docstrings at all produces
  thirty.
- The stubs `by` navigates into are library files, and the IDE is now told so. `by` carries typeshed
  inside its own binary and extracts it into its cache — `~/.cache/ty/vendored/typeshed` on macOS
  and Linux, `%LOCALAPPDATA%\ty\cache` on Windows. That is outside every content root, so the files
  are not project files, and they are ordinary writable files, so they are not read-only either:
  Reader Mode's default — libraries and read-only files — passed them over, which is why a docstring
  in typeshed sat there as source while the same docstring in a Kotlin library renders on sight.
  Registering the root as a library fixes that where it was actually wrong, and the rest follows —
  the stubs appear under External Libraries, join the "Project and Libraries" scope, and turn up in
  Navigate | File. Editing one is meaningless anyway; the extractor rewrites it from the binary.
- Pressing OK in *Settings | basedpython* no longer throws when the `.py` handling has changed, and
  no longer discards the settings below it. Telling the platform that file types changed fires a
  roots change, and `ProjectRootManagerImpl.fireBeforeRootsChanged` asserts write access — but a
  settings dialog applies under a write-*intent* read action, which is a weaker lock and not the
  same thing (`SettingsNonModalDialog.applyWithWriteIntent`). The assertion threw out of `apply()`
  half way down, so every setting written after that line — the per-capability `by` and `buff`
  toggles, the inlay redraw, the language-server reload — was silently skipped, and the one change
  that triggered it was not applied either. It now goes through a write action, the way the roots
  rescan beside it already did.

[Unreleased]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.14...HEAD
[0.0.14]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.13...0.0.14
[0.0.13]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.12...0.0.13
[0.0.12]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.11...0.0.12
[0.0.11]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.10...0.0.11
[0.0.10]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.9...0.0.10
[0.0.9]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.8.2...0.0.9
[0.0.8]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.7.2...0.0.8
[0.0.7]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.6.1...0.0.7
[0.0.6]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.5...0.0.6
[0.0.5]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.4...0.0.5
[0.0.4]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.3...0.0.4
[0.0.3]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.2...0.0.3
[0.0.2]: https://github.com/KotlinIsland/basedpython-intellij/commits/0.0.2
[0.0.8.2]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.8.1...0.0.8.2
[0.0.8.1]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.8...0.0.8.1
[0.0.7.2]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.7.1...0.0.7.2
[0.0.7.1]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.7...0.0.7.1
[0.0.6.1]: https://github.com/KotlinIsland/basedpython-intellij/compare/0.0.6...0.0.6.1
