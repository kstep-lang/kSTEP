#!/usr/bin/env python3
"""Self-test for the pure parts of smoke-windows-natives.py, on every operating system.

Run: python3 -m unittest discover -s scripts/ci -p 'test_*.py'
"""

from __future__ import annotations

import hashlib
import importlib.util
import sys
import tempfile
import unittest
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location("smoke", Path(__file__).with_name("smoke-windows-natives.py"))
smoke = importlib.util.module_from_spec(_SPEC)
sys.modules["smoke"] = smoke  # dataclasses looks the module up
_SPEC.loader.exec_module(smoke)

BUNDLE = "D:\\a\\_temp\\kstep-natives\\native"
JDK = "C:\\hostedtoolcache\\jdk"
WINDOWS = "C:\\Windows"
EXPECTED = (["msvcp140.dll"], ["TKernel.dll", "freetype.dll"])
GOOD = [
    f"{JDK}\\bin\\java.exe",
    f"{WINDOWS}\\System32\\kernel32.dll",
    f"{JDK}\\bin\\msvcp140.dll",
    f"{BUNDLE}\\TKernel.dll",
    f"{BUNDLE}\\freetype.dll",
]


def check(modules, shared=()):
    return smoke.check_modules(modules, BUNDLE, JDK, WINDOWS, EXPECTED, shared)


class ModulesTest(unittest.TestCase):
    def test_good(self):
        self.assertEqual(check(GOOD), [])

    def test_other_spelling(self):
        self.assertEqual(check([m.upper() for m in GOOD]), [])

    def test_module_from_elsewhere(self):
        for foreign in ("C:\\occt-env\\Library\\bin\\other.dll", "D:\\work\\cwd\\other.dll"):
            self.assertTrue(any("outside" in f for f in check(GOOD + [foreign])), foreign)

    def test_decoy_instead_of_the_bundle(self):
        modules = [m for m in GOOD if not m.endswith("TKernel.dll")] + ["D:\\work\\planted\\TKernel.dll"]
        findings = check(modules)
        self.assertTrue(any("TKernel.dll was not loaded from the bundle" in f for f in findings))
        self.assertTrue(any("also loaded from" in f for f in findings))

    def test_missing_module(self):
        self.assertIn("freetype.dll was not loaded from the bundle", check(GOOD[:-1]))

    def test_second_copy_in_the_windows_folder(self):
        self.assertTrue(check(GOOD + [f"{WINDOWS}\\System32\\TKernel.dll"], shared=()))

    def test_second_copy_of_the_jdk_is_accepted_for_shared_names_only(self):
        modules = GOOD + [f"{JDK}\\bin\\freetype.dll"]
        self.assertEqual(check(modules, shared=["FreeType.dll"]), [])
        self.assertTrue(any("also loaded from" in f for f in check(modules)))

    def test_runtime_twice_or_from_elsewhere(self):
        self.assertTrue(any("exactly once" in f for f in check(GOOD + [f"{WINDOWS}\\System32\\msvcp140.dll"])))
        moved = [m.replace(f"{JDK}\\bin\\msvcp140.dll", f"{BUNDLE}\\msvcp140.dll") for m in GOOD]
        self.assertTrue(any("exactly once" in f for f in check(moved)))


class PureTest(unittest.TestCase):
    def test_clean_env_has_no_conda(self):
        env = smoke.clean_env(WINDOWS, "D:\\tmp", "D:\\planted")
        self.assertEqual(sorted(env), ["PATH", "SystemRoot", "TEMP", "TMP"])
        self.assertEqual(env["PATH"], "C:\\Windows\\System32;C:\\Windows;D:\\planted")
        self.assertNotIn("conda", str(env).lower())
        self.assertNotIn("occt", str(env).lower())

    def test_manifest_names(self):
        text = "# kstep-natives 1 windows-x86-64\nruntime\tmsvcp140.dll\nlibrary\ta.dll\t1\t00\tp\t-\n"
        self.assertEqual(smoke.parse_manifest_names(text), (["msvcp140.dll"], ["a.dll"]))

    def test_adjusted_manifest_line(self):
        with tempfile.TemporaryDirectory() as d:
            native = Path(d)
            (native / "a.dll").write_bytes(b"new content")
            (native / smoke.MANIFEST_NAME).write_bytes(b"head\nlibrary\ta.dll\t1\t00\tp\t-\nlibrary\tb.dll\t1\t00\tp\t-\n")
            smoke.adjust_manifest_line(native, "a.dll")
            data = (native / smoke.MANIFEST_NAME).read_bytes()
            digest = hashlib.sha256(b"new content").hexdigest().encode()
            self.assertEqual(
                data, b"head\nlibrary\ta.dll\t11\t" + digest + b"\tp\t-\nlibrary\tb.dll\t1\t00\tp\t-\n"
            )

    def test_negative_run(self):
        self.assertEqual(smoke.negative_findings(smoke.Result(1, "altered library a", "", []), "altered library a"), [])
        self.assertEqual(len(smoke.negative_findings(smoke.Result(0, "", "", []), "altered")), 2)


if __name__ == "__main__":
    unittest.main()
