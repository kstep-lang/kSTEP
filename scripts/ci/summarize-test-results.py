#!/usr/bin/env python3
"""Markdown summary of JUnit XML results for the Windows job with the native bridges (ADR-0217, ADR-0244).

Usage: summarize-test-results.py [repo-root] [--progress <log>]... [--require-planegcs]. Standard library only.
Reads **/build/test-results/test/TEST-*.xml and the optional progress logs of test-progress.init.gradle.kts (a killed
module leaves no XML, the log still names what was running).
Exit 1 when there are no results or no *Occt* test case actually ran (a run that skipped everything proves nothing),
and with --require-planegcs when the sentinel case BRIDGE_CASE did not run: it calls into the native library and is
skipped without it. Other *PlaneGcs* cases prove nothing, several of them need no bridge.
"""

from __future__ import annotations

import argparse
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path

# (class, test name) that only runs with a loaded PlaneGCS bridge.
BRIDGE_CASE = (
    "dev.kstep.tests.PlaneGcsBridgeSmokeTest",
    "the loaded library reports the documented provenance commit",
)


@dataclass
class Counts:
    tests: int = 0
    failed: int = 0
    skipped: int = 0
    occt_ran: int = 0
    planegcs_bridge_ran: int = 0
    failed_names: list[str] = field(default_factory=list)
    skipped_occt_names: list[str] = field(default_factory=list)
    skipped_planegcs_names: list[str] = field(default_factory=list)


def summarize(root: Path) -> dict[str, Counts]:
    modules: dict[str, Counts] = {}
    for path in sorted(root.glob("**/build/test-results/test/TEST-*.xml")):
        module = path.relative_to(root).parts[0]
        counts = modules.setdefault(module, Counts())
        for case in ET.parse(path).getroot().iter("testcase"):
            cls = case.get("classname", "")
            name = f"{cls}: {case.get('name', '')}"
            is_occt = "Occt" in cls
            is_planegcs = "PlaneGcs" in cls and "PlaneGcsNativeLibrary" not in cls
            counts.tests += 1
            if case.find("skipped") is not None:
                counts.skipped += 1
                if is_occt:
                    counts.skipped_occt_names.append(name)
                if is_planegcs:
                    counts.skipped_planegcs_names.append(name)
                continue
            if is_occt:
                counts.occt_ran += 1
            if (cls, case.get("name", "")) == BRIDGE_CASE:
                counts.planegcs_bridge_ran += 1
            if case.find("failure") is not None or case.find("error") is not None:
                counts.failed += 1
                counts.failed_names.append(name)
    return modules


def markdown(modules: dict[str, Counts]) -> str:
    lines = ["## Test results", "", "| Module | Tests | Failed | Skipped |", "| --- | ---: | ---: | ---: |"]
    lines += [f"| {m} | {c.tests} | {c.failed} | {c.skipped} |" for m, c in sorted(modules.items())]
    for title, names in (
        ("Failed tests", [n for c in modules.values() for n in c.failed_names]),
        ("Skipped Occt tests", [n for c in modules.values() for n in c.skipped_occt_names]),
        ("Skipped PlaneGcs tests", [n for c in modules.values() for n in c.skipped_planegcs_names]),
    ):
        if names:
            lines += ["", f"### {title}", ""] + [f"* `{n}`" for n in names]
    return "\n".join(lines) + "\n"


def progress_markdown(log: Path, top: int = 15) -> str:
    title = f"## Test progress ({log.parent.name}/{log.name})"
    try:
        text = log.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return f"\n{title}\n\nNo progress log found.\n"
    open_cases: dict[tuple[str, str, str], int] = {}
    durations: dict[str, int] = {}
    last_finished = ""
    at_limit: list[tuple[str, str, str]] | None = None
    # The last element is empty, or a line cut off by a killed process: ignored in both cases.
    for line in text.split("\n")[:-1]:
        fields = line.rstrip("\r").split("\t")
        if len(fields) == 2 and fields[1] == "LIMIT":
            at_limit = list(open_cases)
            continue
        if len(fields) != 7 or fields[1] not in ("START", "END"):
            continue
        instant, event, task, cls, name, result, millis = fields
        key = (task, cls, name)
        if event == "START":
            open_cases[key] = open_cases.get(key, 0) + 1
            continue
        if open_cases.get(key, 0) > 1:
            open_cases[key] -= 1
        else:
            open_cases.pop(key, None)
        if millis.isdigit():
            durations[cls] = durations.get(cls, 0) + int(millis)
        last_finished = f"{instant} {task} {cls}: {name} ({result}, {millis} ms)"
    lines = ["", title]
    if at_limit is not None:
        lines += ["", "### Running when the time limit was reached", ""]
        lines += [f"* `{task} {cls}: {name}`" for task, cls, name in at_limit] or ["None."]
    lines += ["", "### Started but not finished", ""]
    lines += [f"* `{task} {cls}: {name}`" for task, cls, name in open_cases] or ["None."]
    lines += ["", "### Last finished test", "", f"`{last_finished}`" if last_finished else "None."]
    slowest = sorted(durations.items(), key=lambda item: (-item[1], item[0]))[:top]
    lines += ["", "### Slowest classes", "", "| Class | Seconds |", "| --- | ---: |"]
    lines += [f"| {cls} | {ms / 1000:.1f} |" for cls, ms in slowest]
    return "\n".join(lines) + "\n"


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(prog="summarize-test-results.py")
    parser.add_argument("root", nargs="?", default=".")
    parser.add_argument("--progress", action="append", default=[], type=Path)
    parser.add_argument("--require-planegcs", action="store_true")
    args = parser.parse_args(argv[1:])
    modules = summarize(Path(args.root).resolve())
    # Test names are not all ASCII; a redirected stdout on Windows would otherwise use the ANSI code page.
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    print(markdown(modules), end="")
    for log in args.progress:
        print(progress_markdown(log), end="")
    if not modules:
        print("\nNo test results found.")
        return 1
    if not any(c.occt_ran for c in modules.values()):
        print("\nNo *Occt* test actually ran.")
        return 1
    if args.require_planegcs and not any(c.planegcs_bridge_ran for c in modules.values()):
        print(f"\nThe PlaneGCS bridge test did not run: {BRIDGE_CASE[0]}: {BRIDGE_CASE[1]}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
