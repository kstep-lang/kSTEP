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


def run(root: Path, *options: str) -> tuple[int, str]:
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = summary.main(["summary", str(root), *options])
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

    def test_require_planegcs(self) -> None:
        cls, name = summary.BRIDGE_CASE
        # Bridge-free PlaneGcs cases that run without any native library.
        write(self.root, "kstep-constraints",
              case("a.PlaneGcsNativeLibraryPlatformTest", "pure"),
              case("a.PlaneGcsSolverG6ValidationTest", "rejects bad input"))
        write(self.root, "kstep-tests",
              case("a.OcctSmokeTest", "runs"),
              case(cls, "the PlaneGCS bridge is available when the build requires it"),
              case(cls, name, "<skipped/>"))
        self.assertEqual(run(self.root)[0], 0)
        code, text = run(self.root, "--require-planegcs")
        self.assertEqual(code, 1)
        self.assertIn(f"{cls}: {name}", text)
        write(self.root, "kstep-tests", case("a.OcctSmokeTest", "runs"), case(cls, name))
        self.assertEqual(run(self.root, "--require-planegcs")[0], 0)

    def test_bridge_case_exists_in_the_sources(self) -> None:
        cls, name = summary.BRIDGE_CASE
        source = Path(__file__).parents[2] / "kstep-tests/src/test/kotlin" / (cls.replace(".", "/") + ".kt")
        self.assertIn(f'"{name}".config(enabled = available)', source.read_text(encoding="utf-8"))

    def test_progress_log(self) -> None:
        def line(event: str, cls: str, name: str, result: str = "", millis: str = "") -> str:
            return f"2026-01-01T00:00:00Z\t{event}\t:m:test\t{cls}\t{name}\t{result}\t{millis}\n"

        write(self.root, "kstep-tests", case("a.OcctSmokeTest", "runs"))
        log = self.root / "progress.log"
        log.write_text(
            "2026-01-01T00:00:00Z\tDAEMON\t1\n"
            + line("START", "a.Slow", "gr\u00f6\u00dfer \u4e2d")
            + line("END", "a.Slow", "gr\u00f6\u00dfer \u4e2d", "SUCCESS", "2500")
            + line("START", "a.Hang", "never ends")
            + line("END", "a.Hang", "never ends", "SUCCESS", "1")[:30],  # cut off by the kill
            encoding="utf-8",
        )
        code, text = run(self.root, "--progress", str(log))
        self.assertEqual(code, 0)
        unfinished = text.split("### Started but not finished")[1].split("###")[0]
        self.assertIn("a.Hang: never ends", unfinished)
        self.assertNotIn("a.Slow", unfinished)
        self.assertIn("a.Slow: gr\u00f6\u00dfer \u4e2d (SUCCESS, 2500 ms)", text)
        self.assertIn("| a.Slow | 2.5 |", text)

    def test_cases_open_at_the_time_limit(self) -> None:
        write(self.root, "kstep-tests", case("a.OcctSmokeTest", "runs"))
        log = self.root / "progress.log"
        log.write_text(
            "2026-01-01T00:00:00Z\tSTART\t:m:test\ta.Hang\tnever ends\t\t\n"
            "2026-01-01T00:00:01Z\tLIMIT\n"
            "2026-01-01T00:00:02Z\tEND\t:m:test\ta.Hang\tnever ends\tSKIPPED\t2000\n",
            encoding="utf-8",
        )
        text = run(self.root, "--progress", str(log))[1]
        section = text.split("### Running when the time limit was reached")[1].split("###")[0]
        self.assertIn("a.Hang: never ends", section)

    def test_missing_progress_log_is_named(self) -> None:
        write(self.root, "kstep-tests", case("a.OcctSmokeTest", "runs"))
        code, text = run(self.root, "--progress", str(self.root / "no.log"))
        self.assertEqual(code, 0)
        self.assertIn("No progress log found.", text)


if __name__ == "__main__":
    unittest.main()
