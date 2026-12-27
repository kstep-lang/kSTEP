#!/usr/bin/env python3
"""Self-test for summarize-test-results.py. Run: python3 -m unittest discover -s scripts/ci -p 'test_*.py'"""

from __future__ import annotations

import contextlib
import importlib.util
import io
import sys
import tempfile
import unittest
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location("summary", Path(__file__).with_name("summarize-test-results.py"))
summary = importlib.util.module_from_spec(_SPEC)
sys.modules["summary"] = summary  # dataclass resolves annotations through sys.modules
_SPEC.loader.exec_module(summary)


def case(cls: str, name: str, child: str = "") -> str:
    return f'<testcase classname="{cls}" name="{name}">{child}</testcase>'


def write(root: Path, module: str, *cases: str) -> None:
    d = root / module / "build" / "test-results" / "test"
    d.mkdir(parents=True, exist_ok=True)
    (d / "TEST-x.xml").write_text(f"<testsuite>{''.join(cases)}</testsuite>", encoding="utf-8")


def run(root: Path) -> tuple[int, str]:
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = summary.main(["summary", str(root)])
    return code, out.getvalue()


class SummarizeTest(unittest.TestCase):
    def setUp(self) -> None:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def test_counts_and_names(self) -> None:
        write(self.root, "kstep-tests",
              case("a.OcctSmokeTest", "runs"),
              case("a.OcctSmokeTest", "breaks", "<failure/>"),
              case("a.OcctSmokeTest", "later", "<skipped/>"),
              case("a.OtherTest", "errors", "<error/>"),
              case("a.OtherTest", "ignored", "<skipped/>"))
        counts = summary.summarize(self.root)["kstep-tests"]
        self.assertEqual((counts.tests, counts.failed, counts.skipped), (5, 2, 2))
        code, text = run(self.root)
        self.assertEqual(code, 0)
        self.assertIn("| kstep-tests | 5 | 2 | 2 |", text)
        self.assertIn("a.OcctSmokeTest: breaks", text)
        self.assertIn("a.OcctSmokeTest: later", text)
        self.assertNotIn("a.OtherTest: ignored", text)

    def test_no_results_fails(self) -> None:
        self.assertEqual(run(self.root)[0], 1)

    def test_only_skipped_occt_tests_fail(self) -> None:
        write(self.root, "kstep-tests",
              case("a.OcctSmokeTest", "later", "<skipped/>"),
              case("a.OtherTest", "runs"))
        self.assertEqual(run(self.root)[0], 1)


if __name__ == "__main__":
    unittest.main()
