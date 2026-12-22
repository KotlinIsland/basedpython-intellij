#!/usr/bin/env bash
# Debug a program with the `by` and `bpd` a release bundles, and make a new project with that `by`,
# before it bundles them.
#
#     .github/scripts/test-bundled-toolchain.sh <python> [basedpython version] [basedpython-debugger version]
#
# The versions default to `basedpythonVersion` and `basedpythonDebuggerVersion` in gradle.properties,
# the pair a release bundles. They are fetched for this machine, basedpython's wheel from its own
# index and basedpython-debugger's from PyPI, by the script the release fetches them with, and
# ByBpdLiveSessionTest runs the whole chain against them —
# `by run`, the plugin's wrapper, `bpd dap`, the plugin's own connection — with a debuggee on
# <python>, which has to be one bpd ships an agent for. ByBpdLauncherLiveSessionTest runs it again as
# on Windows, with `bpd` as `by run`'s launcher itself.
#
# BasedPythonProjectScaffoldLiveTest has that `by init` write each project the New Project wizards
# offer, and `buff` (beside `by`) check it; with a uv on `PATH`, it is synced and `by check`ed too.
#
# Exists because each half passing its own tests says nothing about the pair: plugin 0.0.8 bundled
# by 0.0.4 beside bpd 0.0.1a5, which refuses every launch, as 0.0.4 writes `IN_PLACE = True` into
# `_by_project.py` and a5 cannot read it.
set -euo pipefail

python="${1:?usage: $0 <python> [basedpython version] [basedpython-debugger version]}"
root="$(cd "$(dirname "$0")/../.." && pwd)"
basedpython="${2:-$(sed -n 's/^basedpythonVersion *= *//p' "$root/gradle.properties")}"
debugger="${3:-$(sed -n 's/^basedpythonDebuggerVersion *= *//p' "$root/gradle.properties")}"

case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) slug=linux-x64 ;;
  Linux-aarch64 | Linux-arm64) slug=linux-arm64 ;;
  Darwin-arm64) slug=mac-arm64 ;;
  Darwin-x86_64) slug=mac-x64 ;;
  *) echo "no bundle is built for $(uname -s) $(uname -m)" >&2; exit 1 ;;
esac

bin="$root/build/bundled-toolchain-under-test"
rm -rf "$bin"
python3 "$root/.github/scripts/fetch-bundled-binaries.py" "$slug" "$bin" \
  --basedpython "$basedpython" --basedpython-debugger "$debugger"
echo "by:  $("$bin/by" --version)"
echo "bpd: $("$bin/bpd" --version)"
echo "python: $("$python" --version)"

cd "$root"
BASEDPYTHON_BY_UNDER_TEST="$bin/by" \
BASEDPYTHON_BPD_UNDER_TEST="$bin/bpd" \
BASEDPYTHON_PYTHON_UNDER_TEST="$(command -v "$python")" \
BASEDPYTHON_UV_UNDER_TEST="$(command -v uv || true)" \
BASEDPYTHON_LIVE_SESSION_REQUIRED=true \
  ./gradlew test \
    --tests 'dev.basedpython.pycharm.debug.bpd.ByBpdLiveSessionTest' \
    --tests 'dev.basedpython.pycharm.debug.bpd.ByBpdLauncherLiveSessionTest' \
    --tests 'dev.basedpython.pycharm.project.BasedPythonProjectScaffoldLiveTest' \
    --console=plain
