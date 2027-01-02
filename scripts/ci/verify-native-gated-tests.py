#!/usr/bin/env python3
"""Guard against native-gated tests that silently skip in CI (ADR-0184).

Jobs that pass -Pkstep.occt.require=true / -Pkstep.planegcs.require=true must actually run the OCCT /
PlaneGCS-gated tests. A property name that drifted would make every gated case revert to a silent skip
while the job stays green. This script replaces the former name-glob-only check:

1. It scans the test sources for every class that references the gate (OcctAvailability /
   kstep.occt.require, PlaneGcsAvailability / kstep.planegcs.require) and derives the fully qualified
   class names from the package line and the class declarations. For every such class a result file
   TEST-<fqcn>.xml must exist (class renamed, moved or never run -> error), unless the class is listed
   in the allowlist with a reason (and the allowlist entry itself must still match a real class).
2. As before, at least one TEST-*Occt*.xml / TEST-*PlaneGcs*.xml must exist (lower bound).
3. In all those result files (except those of allowlisted classes) only testcases whose name carries one of the two fixed markers may be skipped.
   A class that ran zero tests is an error. No other skip is ever tolerated; the markers must not grow.

Allowlist file: one entry per line, `fully.qualified.ClassName | platforms | reason`, platforms being `all` or a
comma list of `linux`, `macos`, `windows`. Blank lines and lines starting with `#` are ignored.

Exit status: 0 ok, 1 guard violated, 2 usage or input error. Output uses GitHub ::error:: annotations.
"""

from __future__ import annotations

import argparse
import fnmatch
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

# Kotest cases deliberately inverse-gated (`.config(enabled = !available)`): they assert graceful degradation
# when the native bridge is UNAVAILABLE, so in a job that requires it they are expected to skip.
INVERSE_GATED_MARKER = "fails predictably when the native bridge is unavailable"
# OcctFreeCadImportTest's live case needs the FreeCAD application, which the runners do not install.
FREECAD_GATED_MARKER = "skipped when FreeCAD is not installed"
MARKERS = (INVERSE_GATED_MARKER, FREECAD_GATED_MARKER)

KINDS = {
    "occt": {
        "label": "OCCT",
        "symbols": ("OcctAvailability", "kstep.occt.require"),
        "name_glob": "TEST-*Occt*.xml",
        "flag": "-Pkstep.occt.require=true",
    },
    "planegcs": {
        "label": "PlaneGCS",
        "symbols": ("PlaneGcsAvailability", "kstep.planegcs.require"),
        "name_glob": "TEST-*PlaneGcs*.xml",
        "flag": "-Pkstep.planegcs.require=true",
    },
}

PACKAGE_RE = re.compile(r"^\s*package\s+([\w.]+)", re.MULTILINE)
# A top-level, concrete test class: not abstract/open/sealed/interface, name ends in Test/Tests/Spec.
CLASS_RE = re.compile(
    r"^(?P<mods>(?:(?:private|internal|public|abstract|open|sealed|data|inner)\s+)*)class\s+(?P<name>\w+(?:Test|Tests|Spec))\b",
    re.MULTILINE,
)


def find_test_sources(root: Path):
    for path in sorted(root.glob("**/src/test/kotlin/**/*.kt")):
        if "build" in path.relative_to(root).parts:
            continue
        yield path


def gated_classes(root: Path, symbols, excluded_symbols=()) -> dict[str, Path]:
    """FQCN -> source file for every concrete test class in a file that references one of the symbols.

    Files that also reference one of excluded_symbols are left out: in a job without OCCT, a test that needs
    both bridges skips because of OCCT and says nothing about PlaneGCS."""
    found: dict[str, Path] = {}
    for path in find_test_sources(root):
        text = path.read_text(encoding="utf-8", errors="replace")
        if not any(symbol in text for symbol in symbols):
            continue
        if any(symbol in text for symbol in excluded_symbols):
            continue
        package = PACKAGE_RE.search(text)
        prefix = package.group(1) + "." if package else ""
        for match in CLASS_RE.finditer(text):
            mods = match.group("mods").split()
            if any(m in ("abstract", "open", "sealed", "inner") for m in mods):
                continue
            found[prefix + match.group("name")] = path
    return found


def parse_allowlist(path: Path | None, platform: str):
    """Returns {fqcn: reason} for entries applying to this platform, and the set of all listed fqcns."""
    applicable: dict[str, str] = {}
    listed: set[str] = set()
    errors: list[str] = []
    if path is None or not path.exists():
        return applicable, listed, errors
    for number, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = [p.strip() for p in line.split("|")]
        if len(parts) != 3 or not all(parts):
            errors.append(f"{path}:{number}: expected 'fqcn | platforms | reason' with a non-empty reason")
            continue
        fqcn, platforms, reason = parts
        wanted = {p.strip() for p in platforms.split(",")}
        if not wanted <= {"all", "linux", "macos", "windows"}:
            errors.append(f"{path}:{number}: unknown platform list '{platforms}'")
            continue
        listed.add(fqcn)
        if "all" in wanted or platform in wanted:
            applicable[fqcn] = reason
    return applicable, listed, errors


def result_files(root: Path) -> dict[str, Path]:
    """Test class name (from the file name) -> result file, for all JUnit XML reports below root."""
    files: dict[str, Path] = {}
    for path in root.glob("**/build/test-results/test/TEST-*.xml"):
        files[path.name[len("TEST-") : -len(".xml")]] = path
    return files


def skipped_without_marker(path: Path) -> tuple[list[str], int]:
    unexpected: list[str] = []
    total = 0
    for testcase in ET.parse(path).getroot().iter("testcase"):
        total += 1
        if testcase.find("skipped") is None:
            continue
        name = testcase.get("name", "<unnamed>")
        if any(marker in name for marker in MARKERS):
            continue
        unexpected.append(f"{path.name}::{name}")
    return unexpected, total


def verify(root: Path, kinds: list[str], platform: str, allowlist_path: Path | None) -> list[str]:
    errors: list[str] = []
    allowed, listed, allow_errors = parse_allowlist(allowlist_path, platform)
    errors.extend(allow_errors)
    results = result_files(root)
    all_gated: dict[str, Path] = {}
    summary: list[str] = []
    for kind in kinds:
        spec = KINDS[kind]
        label = spec["label"]
        # OCCT is not required in this job (planegcs only): sources that also need OCCT cannot run here.
        excluded = KINDS["occt"]["symbols"] if kind == "planegcs" and "occt" not in kinds else ()
        gated = gated_classes(root, spec["symbols"], excluded)
        all_gated.update(gated)
        glob_files = {name: p for name, p in results.items() if fnmatch.fnmatch(f"TEST-{name}.xml", spec["name_glob"])}
        if not glob_files:
            errors.append(
                f"No {label} test result files matched {spec['name_glob']}: the {label} test classes were renamed or moved, "
                f"or {spec['flag']} never reached Gradle, so this job would give no {label} coverage at all."
            )
        if not gated:
            errors.append(f"No test class referencing {' / '.join(spec['symbols'])} was found under {root}: the source scan is broken.")
        to_check: dict[str, Path] = dict(glob_files)
        missing: list[str] = []
        for fqcn in sorted(gated):
            path = results.get(fqcn)
            if path is None:
                missing.append(fqcn)
            else:
                to_check[fqcn] = path
        # An allowlisted class is exempt from both checks (it may be absent, or skip), because it does not
        # take part in the gate in this job; every entry carries its reason in the allowlist file.
        missing = [fqcn for fqcn in missing if fqcn not in allowed]
        to_check = {fqcn: path for fqcn, path in to_check.items() if fqcn not in allowed}
        if missing:
            errors.append(
                f"{len(missing)} {label}-gated test class(es) have no result file (renamed, moved, or never run in this job): "
                + "; ".join(missing)
                + ". If a class legitimately does not run here, list it in the allowlist with a reason."
            )
        unexpected: list[str] = []
        empty: list[str] = []
        for path in to_check.values():
            skipped, total = skipped_without_marker(path)
            unexpected.extend(skipped)
            if total == 0:
                empty.append(path.name)
        if empty:
            errors.append(f"{label}-gated test class(es) ran zero tests: " + "; ".join(sorted(empty)))
        if unexpected:
            errors.append(
                f"{len(unexpected)} {label}-gated test(s) were skipped although {spec['flag']} was passed. The -P property "
                "name has likely drifted from what the build scripts read, so every availability-gated case silently fell "
                "back to a skip. Unexpectedly skipped: " + "; ".join(unexpected)
            )
        summary.append(
            f"{label}: {len(gated)} gated class(es) found in the sources, {len(to_check)} result file(s) checked, "
            f"{len([c for c in gated if c in allowed])} allowlisted"
        )
    # An allowlist is shared by all jobs, so "stale" is judged against the classes of every gate, not only the
    # kinds this job checks (the job without OCCT only passes --kind planegcs).
    for spec in KINDS.values():
        all_gated.update(gated_classes(root, spec["symbols"]))
    stale = sorted(f for f in listed if f not in all_gated)
    if stale:
        errors.append("Allowlist entries that match no gated test class (stale, remove them): " + "; ".join(stale))
    if not errors:
        for line in summary:
            print("OK: " + line + ", no unexpectedly skipped testcase.")
    return errors


def main(argv: list[str]) -> int:
    # Test names may hold any character; a Windows console code page must not end the guard with an encoding error.
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--kind", action="append", choices=sorted(KINDS), required=True)
    parser.add_argument("--platform", choices=("linux", "macos", "windows"), required=True)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--allowlist", type=Path, default=None)
    args = parser.parse_args(argv)
    if not args.root.is_dir():
        print(f"::error::root {args.root} is not a directory", file=sys.stderr)
        return 2
    try:
        errors = verify(args.root, args.kind, args.platform, args.allowlist)
    except ET.ParseError as e:
        # A result file in an unexpected shape must fail loudly, never short-circuit to green.
        print(f"::error::unreadable test result file: {e}", file=sys.stderr)
        return 2
    for error in errors:
        print("::error::" + error)
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
