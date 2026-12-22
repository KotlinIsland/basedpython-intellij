"""Fetch the toolchain a bundle carries, for one platform, out of basedpython's and
basedpython-debugger's releases.

    python fetch-bundled-binaries.py <platform slug> <output dir> \\
        --basedpython <version> --basedpython-debugger <version>

`by` and `buff` come from the `basedpython` wheel, on basedpython's own package index, and `bpd` and
the agents it loads into a debuggee from the `basedpython-debugger` wheel, on PyPI. The output
directory becomes the plugin's `bin/`: the executables at its top, and `bpd`'s `agents/<tag>/` beside
`bpd`, which is where `bpd` looks for them.

basedpython from its own index, not PyPI: a pre-release goes nowhere else, and 0.0.9's PyPI upload
failed part way, leaving 5 of its wheels there and none for linux-x64, windows-x64 or windows-arm64.
The index (https://kotlinisland.github.io/basedpython/simple/) lists the wheels attached to each
GitHub release, each link with its SHA-256. Not the release's `basedpython-<target>` archives either:
0.0.10b1 was published without its macOS ones, and its mac-arm64 wheel was added to the release
afterwards. The two hold the same binaries: measured on 0.0.10b1, `by` and `buff` are byte for byte the
archive's on linux-x64 and windows-x64, as they were on 0.0.9 on mac-arm64 and linux-arm64.

The CI half of the plugin's own download (`ByBinaryDownloadPlan`): the same wheel-tag rules per
platform slug, the same `.data/scripts/` entries, and the same refusal of a file that is yanked or
carries no SHA-256. Keep `WHEEL_TAGS` in step with `ByBinaryDownloadPlan.Platform`, glibc on Linux for
the reason given there.

Fails, rather than picking something close, when a release has no file for the platform or more
than one: a release that silently lost a target is what this exists to catch. The one exception is
declared in `NOT_PUBLISHED`, with the reason.

Retries what a network drops, a few times with a pause between: plugin 0.0.11's windows-arm64 job
failed its release on one `SSLEOFError`, PyPI's CDN cutting the TLS handshake for the wheel short,
and passed when re-run. An answer a server gives is not retried, a 404 or a SHA-256 that does not
match failing at once, except a 429 or a 5xx: those are PyPI, GitHub or their CDNs having a bad
moment, not the release lacking a file.
"""

import argparse
import hashlib
import http.client
import json
import shutil
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from html.parser import HTMLParser
from pathlib import Path

# slug -> (whether a single platform tag runs there, executable suffix).
# Mirrors ByBinaryDownloadPlan.Platform, glibc-only on Linux for the reason given there.
WHEEL_TAGS = {
    "mac-arm64": (lambda t: t.startswith("macosx_") and t.endswith("_arm64"), ""),
    "mac-x64": (lambda t: t.startswith("macosx_") and t.endswith("_x86_64"), ""),
    "linux-x64": (lambda t: t.startswith("manylinux") and t.endswith("_x86_64"), ""),
    "linux-arm64": (lambda t: t.startswith("manylinux") and t.endswith("_aarch64"), ""),
    "windows-x64": (lambda t: t == "win_amd64", ".exe"),
    "windows-arm64": (lambda t: t == "win_arm64", ".exe"),
}

# basedpython's own package index, a PEP 503 one in HTML.
BASEDPYTHON_INDEX = "https://kotlinisland.github.io/basedpython/simple/basedpython/"

# distribution -> its executables
EXECUTABLES = {
    "basedpython": ["by", "buff"],
    "basedpython-debugger": ["bpd"],
}

# distribution -> directories under its wheel's `.data/data/` to copy
WHEEL_DATA_DIRS = {
    "basedpython-debugger": ["agents"],
}

# (distribution, slug) -> why that distribution publishes no wheel for that platform. A bundle for
# the platform goes without it, and the IDE looks for it where it looks for an installed one.
NOT_PUBLISHED = {
    ("basedpython-debugger", "windows-arm64"): (
        "basedpython-debugger has never built or tested windows-arm64, and publishes no wheel for "
        "it on purpose (its docs/development/releasing.md)"
    ),
}


# How long a connection may go without a byte, each socket operation's timeout, not the whole
# download's: a connection silent this long is stuck, and is retried. Without one, a stalled
# connection hangs the job until GitHub cancels it. basedpython 0.0.10b1's wheels are 35 to 41 MB.
TIMEOUT_S = 60
ATTEMPTS = 5
# Before the 2nd, 3rd, ... attempt.
PAUSES_S = [2, 5, 15, 30]


def transient(error: BaseException) -> bool:
    """Whether trying again could get another answer: the connection failed, not the request."""
    if isinstance(error, urllib.error.HTTPError):
        return error.code == 429 or error.code >= 500
    # URLError wraps what failed opening the connection: DNS, a refusal, a TLS handshake cut short.
    if isinstance(error, urllib.error.URLError) and isinstance(error.reason, BaseException):
        error = error.reason
    # A certificate that does not verify is an answer, and a wrong one would be one every attempt.
    if isinstance(error, ssl.SSLCertVerificationError):
        return False
    # Once the body is being read, the failures arrive bare: a TLS record cut short is an SSLError,
    # a reset a ConnectionError, a body short of its Content-Length IncompleteRead.
    return isinstance(
        error, (urllib.error.URLError, http.client.HTTPException, ssl.SSLError, ConnectionError, TimeoutError)
    )


def download(url: str) -> bytes:
    """What `url` serves, retrying transient failures."""
    for attempt in range(1, ATTEMPTS + 1):
        try:
            with urllib.request.urlopen(url, timeout=TIMEOUT_S) as response:
                # All of it in one read(), which raises IncompleteRead for a body that ends short of
                # its Content-Length. Copied out in chunks, as shutil.copyfileobj does, the same
                # body ended without an error (measured with Python 3.14's http.client, a body cut
                # 10 bytes into 1000), and the file would have failed its SHA-256 instead.
                return response.read()
        except Exception as error:
            if attempt == ATTEMPTS or not transient(error):
                raise
            pause = PAUSES_S[attempt - 1]
            print(f"{url}: attempt {attempt} of {ATTEMPTS} failed ({error!r}); again in {pause} s", file=sys.stderr)
            time.sleep(pause)
    raise AssertionError("unreachable")


def runs_wheel(filename: str, tag_runs) -> bool:
    if not filename.endswith(".whl"):
        return False
    tags = filename.removesuffix(".whl").rsplit("-", 1)[-1]
    return any(tag_runs(tag) for tag in tags.split("."))


def fetch(distribution: str, version: str, slug: str, out: Path) -> None:
    if (distribution, slug) in NOT_PUBLISHED:
        print(f"{slug}: no {distribution}: {NOT_PUBLISHED[distribution, slug]}")
        return
    out.mkdir(parents=True, exist_ok=True)
    fetch_wheel(distribution, version, slug, out)


class Links(HTMLParser):
    """The files a PEP 503 project page links to, in the shape of PyPI's JSON `urls`."""

    def __init__(self, page: str) -> None:
        super().__init__()
        self.page = page
        self.files: list[dict] = []

    def handle_starttag(self, tag: str, attrs: list) -> None:
        attributes = dict(attrs)
        if tag != "a" or not attributes.get("href"):
            return
        url, fragment = urllib.parse.urldefrag(urllib.parse.urljoin(self.page, attributes["href"]))
        algorithm, _, digest = fragment.partition("=")
        self.files.append(
            {
                "filename": urllib.parse.unquote(url.rsplit("/", 1)[-1]),
                "url": url,
                "digests": {algorithm: digest} if digest else {},
                # PEP 592: present, with or without a reason, is yanked.
                "yanked": "data-yanked" in attributes,
            }
        )


def published(distribution: str, version: str) -> list[dict]:
    """The files `distribution` published as `version`."""
    if distribution != "basedpython":
        return json.loads(download(f"https://pypi.org/pypi/{distribution}/{version}/json"))["urls"]
    links = Links(BASEDPYTHON_INDEX)
    links.feed(download(BASEDPYTHON_INDEX).decode())
    # A wheel's version is its filename's second field, and an sdist's its last before `.tar.gz`
    return [
        f
        for f in links.files
        if f["filename"].removesuffix(".tar.gz").split("-")[1:2] == [version]
    ]


def fetch_wheel(distribution: str, version: str, slug: str, out: Path) -> None:
    """The executables and data directories of `distribution`'s wheel `version` for `slug`."""
    tag_runs, exe = WHEEL_TAGS[slug]
    scripts, data_dirs = EXECUTABLES[distribution], WHEEL_DATA_DIRS.get(distribution, [])
    files = published(distribution, version)

    wheels = [
        f
        for f in files
        if not f.get("yanked") and f.get("digests", {}).get("sha256") and runs_wheel(f["filename"], tag_runs)
    ]
    if len(wheels) != 1:
        available = "\n  ".join(sorted(f["filename"] for f in files))
        sys.exit(
            f"{distribution} {version} has {len(wheels)} wheels for {slug}, expected exactly one. "
            f"Files in the release:\n  {available}"
        )
    wheel = wheels[0]
    print(f"{slug}: {wheel['filename']}")

    archive = out / wheel["filename"]
    archive.write_bytes(download(wheel["url"]))
    digest = hashlib.sha256(archive.read_bytes()).hexdigest()
    if digest != wheel["digests"]["sha256"].lower():
        sys.exit(f"{wheel['filename']}: SHA-256 {digest}, the index says {wheel['digests']['sha256']}")

    with zipfile.ZipFile(archive) as zf:
        names = zf.namelist()
        for script in scripts:
            name = script + exe
            entries = [e for e in names if e.endswith(f".data/scripts/{name}")]
            if len(entries) != 1:
                sys.exit(f"{wheel['filename']}: expected one .data/scripts/{name}, found {entries}")
            target = out / name
            target.write_bytes(zf.read(entries[0]))
            target.chmod(0o755)
        for directory in data_dirs:
            marker = f".data/data/{directory}/"
            entries = [e for e in names if marker in e and not e.endswith("/")]
            if not entries:
                sys.exit(f"{wheel['filename']}: nothing under .data/data/{directory}/")
            for entry in entries:
                target = out / directory / entry.split(marker, 1)[1]
                target.parent.mkdir(parents=True, exist_ok=True)
                with zf.open(entry) as source, open(target, "wb") as sink:
                    shutil.copyfileobj(source, sink)
    archive.unlink()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("slug", choices=sorted(WHEEL_TAGS))
    parser.add_argument("out", type=Path)
    for distribution in EXECUTABLES:
        parser.add_argument(f"--{distribution}", required=True, metavar="VERSION")
    args = parser.parse_args()
    for distribution in EXECUTABLES:
        fetch(distribution, getattr(args, distribution.replace("-", "_")), args.slug, args.out)


if __name__ == "__main__":
    main()
