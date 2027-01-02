#!/usr/bin/env python3
"""Self-test for verify-native-gated-tests.py. Run: python3 -m unittest discover -s scripts/ci -p 'test_*.py'"""

from __future__ import annotations

import importlib.util
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location("guard", Path(__file__).with_name("verify-native-gated-tests.py"))
guard = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(guard)

INVERSE = "makeBox fails predictably when the native bridge is unavailable"
FREECAD = "live case skipped when FreeCAD is not installed"


def source(package: str, cls: str, symbol: str = "OcctAvailability", mods: str = "") -> str:
    return f"package {package}\n\nimport x.{symbol}\n\n{mods}class {cls} : StringSpec({{ {symbol}.Available }})\n"


def report(cases: list[tuple[str, bool]]) -> str:
    body = ""
    for name, skipped in cases:
        body += f'<testcase name="{name}" classname="x" time="0.1">' + ("<skipped/>" if skipped else "") + "</testcase>"
    return f'<?xml version="1.0"?><testsuite name="x" tests="{len(cases)}">{body}</testsuite>'


class GuardTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def add_source(self, module: str, package: str, cls: str, **kw):
        path = self.root / module / "src/test/kotlin" / package.replace(".", "/") / f"{cls}.kt"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source(package, cls, **kw))

    def add_report(self, module: str, fqcn: str, cases):
        path = self.root / module / "build/test-results/test" / f"TEST-{fqcn}.xml"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(report(cases))

    def run_guard(self, kinds=("occt",), platform="linux", allow: str | None = None):
        allow_path = None
        if allow is not None:
            allow_path = self.root / "allow.txt"
            allow_path.write_text(allow)
        return guard.verify(self.root, list(kinds), platform, allow_path)

    def test_all_classes_ran_passes(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_source("kstep-a", "dev.a", "HelixValidationTest")  # no 'Occt' in the name
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False), (INVERSE, True)])
        self.add_report("kstep-a", "dev.a.HelixValidationTest", [("ok", False)])
        self.assertEqual(self.run_guard(), [])

    def test_marker_skips_are_allowed(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False), (INVERSE, True), (FREECAD, True)])
        self.assertEqual(self.run_guard(), [])

    def test_unexpected_skip_fails_also_in_a_class_without_occt_in_its_name(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_source("kstep-a", "dev.a", "HelixValidationTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        self.add_report("kstep-a", "dev.a.HelixValidationTest", [("does the thing", True)])
        errors = self.run_guard()
        self.assertEqual(len(errors), 1)
        self.assertIn("HelixValidationTest", errors[0])
        self.assertIn("does the thing", errors[0])

    def test_whole_class_skipped_without_marker_fails(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("a", True), ("b", True)])
        self.assertTrue(self.run_guard())

    def test_missing_result_file_fails(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_source("kstep-a", "dev.a", "RenamedTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        errors = self.run_guard()
        self.assertEqual(len(errors), 1)
        self.assertIn("dev.a.RenamedTest", errors[0])

    def test_allowlist_exempts_a_missing_class_but_only_on_its_platform(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_source("kstep-d", "dev.d", "ComposeOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        allow = "# comment\ndev.d.ComposeOcctTest | linux | runs only on macOS in the desktop job\n"
        self.assertEqual(self.run_guard(allow=allow, platform="linux"), [])
        self.assertTrue(self.run_guard(allow=allow, platform="macos"))

    def test_windows_unmarked_skip_and_missing_class_fail(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_source("kstep-a", "dev.a", "GoneTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("posix only", True)])
        errors = self.run_guard(platform="windows")
        self.assertTrue(any("dev.a.GoneTest" in e for e in errors))
        self.assertTrue(any("posix only" in e for e in errors))

    def test_windows_is_an_allowlist_platform_and_linux_entries_do_not_exempt_it(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_source("kstep-d", "dev.d", "ComposeOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        self.assertTrue(self.run_guard(allow="dev.d.ComposeOcctTest | linux | elsewhere\n", platform="windows"))
        self.assertEqual(self.run_guard(allow="dev.d.ComposeOcctTest | windows | elsewhere\n", platform="windows"), [])

    def test_unknown_allowlist_platform_fails(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        errors = self.run_guard(allow="dev.a.FooOcctTest | beos | reason\n", platform="windows")
        self.assertTrue(any("unknown platform" in e for e in errors))

    def test_command_line_accepts_windows_and_prints_non_ascii_names_on_a_code_page(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False), ("name \u4e2d", True)])
        script = Path(__file__).with_name("verify-native-gated-tests.py")
        result = subprocess.run(
            [sys.executable, str(script), "--kind", "occt", "--platform", "windows", "--root", str(self.root)],
            capture_output=True,
            env={**os.environ, "PYTHONIOENCODING": "cp1252"},
        )
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("name \u4e2d", result.stdout.decode("utf-8"))

    def test_allowlisted_class_may_skip_but_others_may_not(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_source("kstep-a", "dev.a", "BenchTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        self.add_report("kstep-a", "dev.a.BenchTest", [("timing", True)])
        self.assertTrue(self.run_guard())
        self.assertEqual(self.run_guard(allow="dev.a.BenchTest | all | opt-in benchmark, off by default\n"), [])

    def test_allowlist_does_not_exempt_unexpected_skips_in_other_classes(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", True)])
        allow = "dev.other.GhostTest | all | not here\n"
        errors = self.run_guard(allow=allow)
        self.assertTrue(any("skipped although" in e for e in errors))

    def test_allowlist_entry_of_the_other_gate_is_not_stale(self):
        self.add_source("kstep-c", "dev.c", "PlaneGcsSolverTest", symbol="PlaneGcsAvailability")
        self.add_source("kstep-a", "dev.a", "BenchOcctTest")
        self.add_report("kstep-c", "dev.c.PlaneGcsSolverTest", [("ok", False)])
        allow = "dev.a.BenchOcctTest | all | occt-only benchmark\n"
        self.assertEqual(self.run_guard(kinds=("planegcs",), allow=allow), [])

    def test_planegcs_only_job_ignores_classes_that_also_need_occt(self):
        # the job without OCCT passes --kind planegcs only: a class needing both bridges skips there because of OCCT
        self.add_source("kstep-c", "dev.c", "PlaneGcsSolverTest", symbol="PlaneGcsAvailability")
        self.add_report("kstep-c", "dev.c.PlaneGcsSolverTest", [("ok", False)])
        both = self.root / "kstep-c/src/test/kotlin/dev/c/CliSketchExportTest.kt"
        both.write_text("package dev.c\n\nclass CliSketchExportTest : StringSpec({ OcctAvailability.Available; PlaneGcsAvailability.Available })\n")
        self.add_report("kstep-c", "dev.c.CliSketchExportTest", [("sketch export", True)])
        self.assertEqual(self.run_guard(kinds=("planegcs",)), [])
        errors = self.run_guard(kinds=("occt", "planegcs"))
        self.assertTrue(any("skipped although" in e for e in errors))

    def test_stale_allowlist_entry_fails(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        errors = self.run_guard(allow="dev.gone.OldTest | all | was removed\n")
        self.assertTrue(any("stale" in e for e in errors))

    def test_allowlist_entry_needs_a_reason(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        errors = self.run_guard(allow="dev.a.FooOcctTest | all |\n")
        self.assertTrue(any("non-empty reason" in e for e in errors))

    def test_no_result_files_at_all_fails(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        errors = self.run_guard()
        self.assertTrue(any("No OCCT test result files matched" in e for e in errors))

    def test_empty_class_fails(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [])
        self.assertTrue(any("zero tests" in e for e in self.run_guard()))

    def test_helper_only_reference_without_test_class_is_not_expected(self):
        path = self.root / "kstep-a/src/test/kotlin/dev/a/OcctSupport.kt"
        path.parent.mkdir(parents=True)
        path.write_text("package dev.a\n\nobject OcctSupport { val a = OcctAvailability.Available }\n")
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        self.assertEqual(self.run_guard(), [])

    def test_abstract_base_class_is_not_expected(self):
        self.add_source("kstep-a", "dev.a", "BaseOcctTest", mods="abstract ")
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        self.assertEqual(self.run_guard(), [])

    def test_planegcs_kind_is_checked_independently(self):
        self.add_source("kstep-c", "dev.c", "SolverTest", symbol="PlaneGcsAvailability")
        self.add_report("kstep-c", "dev.c.SolverTest", [("ok", False)])
        errors = self.run_guard(kinds=("planegcs",))
        # no TEST-*PlaneGcs*.xml: the name-glob lower bound still bites
        self.assertTrue(any("No PlaneGCS test result files matched" in e for e in errors))

    def test_planegcs_inverse_marker_skip_allowed(self):
        self.add_source("kstep-c", "dev.c", "PlaneGcsSolverTest", symbol="PlaneGcsAvailability")
        self.add_report("kstep-c", "dev.c.PlaneGcsSolverTest", [("ok", False), ("solving " + guard.INVERSE_GATED_MARKER, True)])
        self.assertEqual(self.run_guard(kinds=("planegcs",)), [])

    def test_new_marker_text_is_not_accepted(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False), ("skipped because it is flaky", True)])
        self.assertTrue(self.run_guard())

    def test_broken_xml_raises(self):
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        path = self.root / "kstep-a/build/test-results/test/TEST-dev.a.FooOcctTest.xml"
        path.parent.mkdir(parents=True)
        path.write_text("<testsuite><testcase")
        with self.assertRaises(Exception):
            self.run_guard()

    def test_build_directories_are_not_scanned_for_sources(self):
        path = self.root / "kstep-a/build/generated/src/test/kotlin/dev/a/GhostOcctTest.kt"
        path.parent.mkdir(parents=True)
        path.write_text(source("dev.a", "GhostOcctTest"))
        self.add_source("kstep-a", "dev.a", "FooOcctTest")
        self.add_report("kstep-a", "dev.a.FooOcctTest", [("ok", False)])
        self.assertEqual(self.run_guard(), [])


if __name__ == "__main__":
    unittest.main()
