#!/usr/bin/env python3
"""Load the Windows native folder in a JVM that cannot fall back on anything else (ADR-0245).

Usage: smoke-windows-natives.py --bundle DIR --java JAVA_EXE --lib DIR --work DIR

DIR of --bundle is the output of bundle-windows-natives.py, --lib the jars of `:kstep-desktop:desktopSmokeLib`, --work
a directory that does not exist yet. NativeSmoke runs with a PATH of the Windows folders only, plus one folder that
holds decoy copies of bundled DLLs; the same decoys lie in the working directory. While it waits, the loaded modules of
this one process are listed and checked. Then the refusals are checked on damaged copies, and that an exchanged LGPL
library with an adjusted manifest line still loads. Windows only; standard library only.

Exit status: 0 ok, 1 a check failed, 2 usage error.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import subprocess
import sys
import threading
import time
from dataclasses import dataclass
from pathlib import Path, PureWindowsPath

MAIN_CLASS = "dev.kstep.desktop.packaging.NativeSmoke"
MANIFEST_NAME = "kstep-natives.tsv"
DEADLINE_SECONDS = 120
DECOYS = ("TKernel.dll", "zlib.dll", "vcomp140.dll", "FreeImage.dll")
# OCCT prints these when it looks for resource files that are not there.
FORBIDDEN_STDERR = ("CSF_", "Resource Manager")
EXCHANGED = "TKernel.dll"


@dataclass(frozen=True)
class Result:
    exit_code: int
    stdout: str
    stderr: str
    modules: list


def clean_env(system_root: str, temp: str, planted: str) -> dict[str, str]:
    """Nothing of the caller: no conda, no JAVA_TOOL_OPTIONS, a PATH of Windows and the decoy folder."""
    root = PureWindowsPath(system_root)
    return {
        "PATH": ";".join([str(root / "System32"), str(root), planted]),
        "SystemRoot": str(root),
        "TEMP": temp,
        "TMP": temp,
    }


def parse_manifest_names(text: str) -> tuple[list[str], list[str]]:
    """(runtime names, library names) of a manifest."""
    runtime: list[str] = []
    libraries: list[str] = []
    for line in text.splitlines():
        cells = line.split("\t")
        if cells[0] == "runtime" and len(cells) == 2:
            runtime.append(cells[1])
        elif cells[0] == "library" and len(cells) > 1:
            libraries.append(cells[1])
    return runtime, libraries


def check_modules(modules, bundle: str, java_home: str, system_root: str, expected, shared) -> list[str]:
    """
    Findings for the module list of the process: every library of the manifest comes from the bundle, every runtime
    library exactly once from the JDK, and nothing is loaded from outside bundle, JDK and Windows folder. A second copy
    of a bundled name is accepted only from the JDK and only for the names in [shared], which both folders hold.
    """
    runtime, libraries = expected
    native = PureWindowsPath(bundle)
    jdk_bin = PureWindowsPath(java_home) / "bin"
    allowed = [native, PureWindowsPath(java_home), PureWindowsPath(system_root)]
    loaded = [PureWindowsPath(m.strip()) for m in modules if m.strip()]
    by_name: dict[str, list[PureWindowsPath]] = {}
    for module in loaded:
        by_name.setdefault(module.name.lower(), []).append(module)
    shared_names = {name.lower() for name in shared}
    findings: list[str] = []
    for name in libraries:
        places = by_name.get(name.lower(), [])
        if not any(p.parent == native for p in places):
            findings.append(f"{name} was not loaded from the bundle")
        for place in places:
            if place.parent != native and not (name.lower() in shared_names and place.parent == jdk_bin):
                findings.append(f"{name} was also loaded from {place.parent}")
    for name in runtime:
        places = by_name.get(name.lower(), [])
        if len(places) != 1 or places[0].parent != jdk_bin:
            findings.append(f"{name} must be loaded exactly once from {jdk_bin}, got {[str(p) for p in places]}")
    for module in loaded:
        if not any(module.is_relative_to(folder) for folder in allowed):
            findings.append(f"loaded from outside bundle, JDK and Windows: {module}")
    return findings


def list_modules(pid: int, system_root: str) -> list[str]:
    powershell = Path(system_root) / "System32" / "WindowsPowerShell" / "v1.0" / "powershell.exe"
    command = f"[Console]::OutputEncoding=[Text.Encoding]::UTF8; (Get-Process -Id {pid}).Modules.FileName"
    done = subprocess.run(
        [str(powershell), "-NoProfile", "-NonInteractive", "-Command", command],
        capture_output=True, timeout=60, check=True,
    )
    return done.stdout.decode("utf-8", errors="replace").splitlines()


def run_smoke(java: str, lib: Path, native: Path, cwd: Path, work: Path, env: dict, extra_args, expect_ok: bool,
              system_root: str) -> Result:
    """One run of NativeSmoke; the modules are listed only for a run that is expected to pass."""
    work.mkdir(parents=True)
    command = [
        java, "-Djava.awt.headless=true", f"-Dkstep.native.bundle.dir={native}", "-cp", str(lib / "*"),
        MAIN_CLASS, str(work), *extra_args,
    ]
    process = subprocess.Popen(
        command, cwd=cwd, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE
    )
    out: list[str] = []
    err: list[str] = []
    ready = threading.Event()
    pid: list[int] = []

    def read(stream, lines: list[str], watch: bool) -> None:
        for raw in iter(stream.readline, b""):
            line = raw.decode("utf-8", errors="replace").rstrip("\r\n")
            lines.append(line)
            if watch and line.startswith("READY "):
                pid.append(int(line.split()[1]))
                ready.set()
        if watch:
            ready.set()

    readers = [
        threading.Thread(target=read, args=(process.stdout, out, True), daemon=True),
        threading.Thread(target=read, args=(process.stderr, err, False), daemon=True),
    ]
    for reader in readers:
        reader.start()
    deadline = time.monotonic() + DEADLINE_SECONDS
    modules: list[str] = []
    try:
        ready.wait(DEADLINE_SECONDS)
        if pid and expect_ok:
            modules = list_modules(pid[0], system_root)
        process.stdin.close()
        process.wait(max(1.0, deadline - time.monotonic()))
    finally:
        if process.poll() is None:
            process.kill()  # only the process started above
            process.wait()
        for reader in readers:
            reader.join(10)
    return Result(process.returncode, "\n".join(out), "\n".join(err), modules)


def positive_findings(result: Result, native: Path, java_home: str, system_root: str) -> list[str]:
    findings = []
    if result.exit_code != 0:
        findings.append(f"exit {result.exit_code}, expected 0")
    findings += [f"stderr mentions {word}" for word in FORBIDDEN_STDERR if word in result.stderr]
    expected = parse_manifest_names((native / MANIFEST_NAME).read_text(encoding="ascii"))
    jdk_names = {p.name.lower() for p in (Path(java_home) / "bin").glob("*.dll")}
    shared = sorted(name for name in expected[1] if name.lower() in jdk_names)
    if shared:
        print(f"names in the bundle and in the JDK: {', '.join(shared)}")
        for module in result.modules:
            if PureWindowsPath(module.strip()).name.lower() in (n.lower() for n in shared):
                print(f"  loaded: {module.strip()}")
    findings += check_modules(result.modules, str(native), java_home, system_root, expected, shared)
    return findings


def negative_findings(result: Result, reason: str) -> list[str]:
    findings = []
    if result.exit_code != 1:
        findings.append(f"exit {result.exit_code}, expected 1")
    if reason not in result.stdout:
        findings.append(f"the output does not say {reason!r}")
    return findings


def _append_byte(path: Path) -> None:
    with path.open("ab") as stream:
        stream.write(b"\0")


def adjust_manifest_line(native: Path, name: str) -> None:
    """What docs/building.adoc describes for an exchanged library: new size and SHA-256 in its line."""
    manifest = native / MANIFEST_NAME
    data = (native / name).read_bytes()
    lines = manifest.read_text(encoding="ascii").splitlines()
    for i, line in enumerate(lines):
        cells = line.split("\t")
        if cells[:2] == ["library", name]:
            cells[2], cells[3] = str(len(data)), hashlib.sha256(data).hexdigest()
            lines[i] = "\t".join(cells)
    manifest.write_bytes("".join(line + "\n" for line in lines).encode("ascii"))


DAMAGES = (
    ("altered", lambda native: _append_byte(native / EXCHANGED), f"altered library {EXCHANGED}"),
    ("missing", lambda native: (native / "zlib.dll").unlink(), "missing library zlib.dll"),
    ("extra", lambda native: (native / "evil.dll").write_bytes(b"not a library"), "evil.dll is not listed"),
)


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(prog="smoke-windows-natives.py")
    for option in ("bundle", "java", "lib", "work"):
        parser.add_argument(f"--{option}", type=Path, required=True)
    args = parser.parse_args(argv)
    # The console of a Windows runner is not UTF-8: a character it cannot print must not end the checks.
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(errors="backslashreplace")
    system_root = os.environ.get("SystemRoot", "")
    native = args.bundle.resolve() / "native"
    if not system_root or not (native / MANIFEST_NAME).is_file() or not args.java.is_file() or not args.lib.is_dir():
        print("::error::smoke-windows-natives: needs Windows, a bundle, java.exe and the jar folder", file=sys.stderr)
        return 2
    if args.work.exists():
        print(f"::error::smoke-windows-natives: --work already exists: {args.work}", file=sys.stderr)
        return 2
    java = os.path.realpath(args.java)
    java_home = str(Path(java).parent.parent)
    work = args.work.resolve()
    cwd, planted, temp = work / "cwd", work / "planted", work / "tmp"
    for folder in (cwd, planted, temp):
        folder.mkdir(parents=True)
    for decoy in DECOYS:
        for folder in (cwd, planted):
            shutil.copyfile(native / decoy, folder / decoy)
    env = clean_env(system_root, str(temp), str(planted))
    failed = False

    def run(name: str, folder: Path, extra, expect_ok: bool) -> Result:
        print(f"--- {name}")
        result = run_smoke(java, args.lib.resolve(), folder, cwd, work / f"run-{name}", env, extra, expect_ok,
                           system_root)
        print(result.stdout)
        print(result.stderr)
        return result

    def report(name: str, findings: list[str]) -> None:
        nonlocal failed
        for finding in findings:
            print(f"::error::smoke-windows-natives: {name}: {finding}")
        failed = failed or bool(findings)
        print(f"{name}: {'FAILED' if findings else 'ok'}")

    def copy_of_bundle(name: str) -> Path:
        return Path(shutil.copytree(native, work / name / "native"))

    for name, extra in (("default", []), ("awt-fonts-first", ["--awt-fonts-first"])):
        result = run(name, native, extra, True)
        report(name, positive_findings(result, native, java_home, system_root))
    for name, damage, reason in DAMAGES:
        folder = copy_of_bundle(name)
        damage(folder)
        report(name, negative_findings(run(name, folder, [], False), reason))
    folder = copy_of_bundle("exchanged")
    _append_byte(folder / EXCHANGED)
    adjust_manifest_line(folder, EXCHANGED)
    report("exchanged", positive_findings(run("exchanged", folder, [], True), folder, java_home, system_root))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
