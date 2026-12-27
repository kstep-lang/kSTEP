#!/usr/bin/env python3
"""Markdown summary of JUnit XML results for the OCCT Windows probe (ADR-0217).

Usage: summarize-test-results.py [repo-root]. Standard library only. Reads **/build/test-results/test/TEST-*.xml.
Exit 1 when there are no results or no *Occt* test case actually ran (a run that skipped everything proves nothing).
"""

from __future__ import annotations

import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path


@dataclass
class Counts:
    tests: int = 0
    failed: int = 0
    skipped: int = 0
    occt_ran: int = 0
    failed_names: list[str] = field(default_factory=list)
    skipped_occt_names: list[str] = field(default_factory=list)


def summarize(root: Path) -> dict[str, Counts]:
    modules: dict[str, Counts] = {}
    for path in sorted(root.glob("**/build/test-results/test/TEST-*.xml")):
        module = path.relative_to(root).parts[0]
        counts = modules.setdefault(module, Counts())
        for case in ET.parse(path).getroot().iter("testcase"):
            cls = case.get("classname", "")
            name = f"{cls}: {case.get('name', '')}"
            is_occt = "Occt" in cls
            counts.tests += 1
            if case.find("skipped") is not None:
                counts.skipped += 1
                if is_occt:
                    counts.skipped_occt_names.append(name)
                continue
            if is_occt:
                counts.occt_ran += 1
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
    ):
        if names:
            lines += ["", f"### {title}", ""] + [f"* `{n}`" for n in names]
    return "\n".join(lines) + "\n"


def main(argv: list[str]) -> int:
    modules = summarize(Path(argv[1] if len(argv) > 1 else ".").resolve())
    # Test names are not all ASCII; a redirected stdout on Windows would otherwise use the ANSI code page.
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    print(markdown(modules), end="")
    if not modules:
        print("\nNo test results found.")
        return 1
    if not any(c.occt_ran for c in modules.values()):
        print("\nNo *Occt* test actually ran.")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
