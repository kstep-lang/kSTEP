#!/usr/bin/env python3
"""Static supply-chain guard (ADR-0187). Usage: check-supply-chain.py [repo-root]. No dependencies, line parsing only.

Checks: (a) every `uses:` is pinned to a 40-hex SHA with a `# v...` comment, (b) dependabot covers actions, gradle and npm,
(c) the verification metadata exists, is switched on and knows the Skiko runtime of all three CI platforms, (d) no workflow
weakens or rewrites the verification, (e) release.yml: job `attest` holds id-token/attestations, `publish` needs it and holds neither, (f) the conda lock file of the
Windows job is well formed and every workflow installs with conda offline only (ADR-0244), (g) the Windows job uploads
reports and logs only, never the native bundle or a DLL (ADR-0245).
Exit 0 = clean, 1 = findings.
"""

from __future__ import annotations

import importlib.util
import re
import sys
from pathlib import Path

USES = re.compile(r"^\s*(?:-\s*)?uses:\s*(\S+)(.*)$")
PINNED = re.compile(r"^[^@\s]+@[0-9a-f]{40}$")
PLATFORMS = ("skiko-awt-runtime-linux-x64", "skiko-awt-runtime-windows-x64", "skiko-awt-runtime-macos-arm64")


def check_pinning(root: Path) -> list[str]:
    out: list[str] = []
    for wf in sorted((root / ".github" / "workflows").glob("*.yml")):
        for n, line in enumerate(wf.read_text().splitlines(), 1):
            m = USES.match(line)
            if not m or m.group(1).startswith("./"):
                continue
            if not PINNED.match(m.group(1)):
                out.append(f"{wf.name}:{n}: action not pinned to a 40-hex SHA: {m.group(1)}")
            elif not re.search(r"#\s*v\d", m.group(2)):
                out.append(f"{wf.name}:{n}: pinned action without a '# vX' version comment: {m.group(1)}")
    return out


def check_dependabot(root: Path) -> list[str]:
    f = root / ".github" / "dependabot.yml"
    if not f.is_file():
        return ["dependabot.yml missing"]
    text = f.read_text()
    out = [f"dependabot.yml: no {e} ecosystem" for e in ("github-actions", "gradle", "npm")
           if not re.search(rf"^\s*-\s*package-ecosystem:\s*{e}\s*$", text, re.M)]
    if not re.search(r"directory:\s*/scripts\s*$", text, re.M):
        out.append("dependabot.yml: npm is not configured for /scripts")
    return out


def check_metadata(root: Path) -> list[str]:
    f = root / "gradle" / "verification-metadata.xml"
    if not f.is_file():
        return ["gradle/verification-metadata.xml missing"]
    text = f.read_text()
    out: list[str] = []
    if not re.search(r"<verify-metadata>\s*true\s*</verify-metadata>", text):
        out.append("verification-metadata.xml: verify-metadata is not true")
    out += [f"verification-metadata.xml: no component for {p}" for p in PLATFORMS
            if not re.search(rf'name="{re.escape(p)}"', text)]
    return out


def check_no_weakening(root: Path) -> list[str]:
    out: list[str] = []
    for wf in sorted((root / ".github" / "workflows").glob("*.yml")):
        for n, line in enumerate(wf.read_text().splitlines(), 1):
            if line.lstrip().startswith("#"):
                continue
            if "dependency-verification" in line or "write-verification-metadata" in line:
                out.append(f"{wf.name}:{n}: workflow touches dependency verification: {line.strip()}")
    return out


def job_block(text: str, job: str) -> str | None:
    m = re.search(rf"^  {re.escape(job)}:\s*$", text, re.M)
    if not m:
        return None
    nxt = re.search(r"^  [A-Za-z0-9_-]+:\s*$", text[m.end():], re.M)
    return text[m.start(): m.end() + nxt.start()] if nxt else text[m.start():]


def check_release(root: Path) -> list[str]:
    f = root / ".github" / "workflows" / "release.yml"
    if not f.is_file():
        return ["release.yml missing"]
    text = f.read_text()
    attest, publish = job_block(text, "attest"), job_block(text, "publish")
    out: list[str] = []
    if attest is None:
        out.append("release.yml: job 'attest' missing")
    else:
        for perm in ("id-token: write", "attestations: write"):
            if not re.search(rf"^\s+{perm}\s*$", attest, re.M):
                out.append(f"release.yml: job 'attest' lacks '{perm}'")
        if re.search(r"^\s+contents:\s*write\s*$", attest, re.M):
            out.append("release.yml: job 'attest' must not have contents: write")
    if publish is None:
        out.append("release.yml: job 'publish' missing")
    else:
        needs = re.search(r"^\s+needs:\s*\[([^\]]*)\]", publish, re.M)
        if not needs or "attest" not in [x.strip() for x in needs.group(1).split(",")]:
            out.append("release.yml: job 'publish' does not need 'attest'")
        for perm in ("id-token", "attestations"):
            if re.search(rf"^\s+{perm}:", publish, re.M):
                out.append(f"release.yml: job 'publish' must not hold '{perm}'")
    return out


CONDA_LOCK = "scripts/ci/occt-windows-x64.lock"
CONDA_INSTALL = re.compile(r"""\bconda(?:\.exe|\.bat)?["']?\s+(?:create|install)\b""", re.IGNORECASE)


def _lock_parser():
    """parse_lock of fetch-conda-packages.py: one definition of the format."""
    spec = importlib.util.spec_from_file_location("fetch_conda", Path(__file__).with_name("fetch-conda-packages.py"))
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module  # dataclasses looks the module up
    spec.loader.exec_module(module)
    return module.parse_lock


def check_conda(root: Path) -> list[str]:
    out: list[str] = []
    lock = root / CONDA_LOCK
    if not lock.is_file():
        out.append(f"{CONDA_LOCK} missing")
    else:
        try:
            _lock_parser()(lock.read_text(encoding="utf-8"))
        except ValueError as e:
            out.append(f"{CONDA_LOCK}: {e}")
    for wf in sorted((root / ".github" / "workflows").glob("*.yml")):
        for n, line in enumerate(wf.read_text(encoding="utf-8").splitlines(), 1):
            if line.lstrip().startswith("#"):
                continue
            if CONDA_INSTALL.search(line) and "--offline" not in line.split():
                out.append(f"{wf.name}:{n}: conda create/install without --offline: {line.strip()}")
    return out


WINDOWS_JOB = "build-native-windows"
WINDOWS_UPLOAD_PATHS = frozenset({"occt-windows/", "**/build/reports/tests/**", "**/build/test-results/**"})
UPLOAD = re.compile(r"^\s*(?:-\s*)?uses:\s*actions/upload-artifact@")


def _upload_paths(lines: list[str], start: int) -> list[str]:
    """The `path:` values of the step whose `uses:` line is lines[start]; [] if there is none."""
    step_indent = None
    for i in range(start, -1, -1):
        stripped = lines[i].lstrip()
        if stripped.startswith("- "):
            step_indent = len(lines[i]) - len(stripped)
            break
    if step_indent is None:
        return []
    for i in range(start + 1, len(lines)):
        stripped = lines[i].lstrip()
        indent = len(lines[i]) - len(stripped)
        if stripped and indent <= step_indent:
            break
        match = re.match(r"path:\s*(.*)$", stripped)
        if not match:
            continue
        value = match.group(1).strip()
        if value not in ("|", "|-", ">", ">-"):
            return [value] if value else []
        block = []
        for line in lines[i + 1:]:
            if line.strip() and len(line) - len(line.lstrip()) <= indent:
                break
            if line.strip():
                block.append(line.strip())
        return block
    return []


def check_windows_uploads(root: Path) -> list[str]:
    """The Windows job holds the native bundle and the conda DLLs: only reports and logs may leave it."""
    f = root / ".github" / "workflows" / "ci.yml"
    job = job_block(f.read_text(encoding="utf-8"), WINDOWS_JOB) if f.is_file() else None
    if job is None:
        return []
    lines = [line for line in job.splitlines() if not line.lstrip().startswith("#")]
    uploads = [i for i, line in enumerate(lines) if UPLOAD.match(line)]
    if len(uploads) != 1:
        return [f"ci.yml: job '{WINDOWS_JOB}' must have exactly one upload-artifact step, found {len(uploads)}"]
    paths = _upload_paths(lines, uploads[0])
    if not paths:
        return [f"ci.yml: job '{WINDOWS_JOB}': the upload step has no path"]
    return [f"ci.yml: job '{WINDOWS_JOB}' must not upload {p}" for p in paths if p not in WINDOWS_UPLOAD_PATHS]


def run(root: Path) -> list[str]:
    return (check_pinning(root) + check_dependabot(root) + check_metadata(root)
            + check_no_weakening(root) + check_release(root) + check_conda(root) + check_windows_uploads(root))


if __name__ == "__main__":
    findings = run(Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve())
    for x in findings:
        print("FAIL:", x)
    print("supply-chain guard:", "FAILED" if findings else "ok")
    sys.exit(1 if findings else 0)
