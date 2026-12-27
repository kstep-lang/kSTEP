#!/usr/bin/env python3
"""Self-test for run-with-watchdog.py. Run: python3 -m unittest discover -s scripts/ci -p 'test_*.py'"""

from __future__ import annotations

import contextlib
import importlib.util
import io
import sys
import tempfile
import unittest
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location("watchdog", Path(__file__).with_name("run-with-watchdog.py"))
watchdog = importlib.util.module_from_spec(_SPEC)
sys.modules["watchdog"] = watchdog
_SPEC.loader.exec_module(watchdog)

# Safety limits are generous on purpose: slow CI runners.
PATIENCE_SECONDS = 60


def python(code: str, *args: str) -> list[str]:
    return [sys.executable, "-c", code, *args]


class WatchdogTest(unittest.TestCase):
    def setUp(self) -> None:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.progress = self.root / "progress.log"
        self.dumped: list[str] = []
        self.killed: list[set[int]] = []

    def run_watchdog(self, command: list[str], limit: float = PATIENCE_SECONDS, stall: float = PATIENCE_SECONDS,
                     dump=None) -> int:
        def record(target: Path, roots: set[int]) -> None:
            self.dumped.append(target.name)

        with contextlib.redirect_stdout(io.StringIO()):
            return watchdog.run(
                command,
                self.progress,
                self.root / "dumps",
                limit,
                stall,
                max_dumps=2,
                dump=dump or record,
                kill_workers=self.killed.append,
                poll_seconds=0.1,
                grace_seconds=0.5,
            )

    def test_exit_codes_are_passed_through(self) -> None:
        for code in (0, 3):
            self.assertEqual(self.run_watchdog(python(f"import sys; sys.exit({code})")), code)
        self.assertEqual(self.dumped, [])
        self.assertEqual(self.killed, [])

    def test_stall_writes_a_dump(self) -> None:
        marker = self.root / "marker"

        def dump(target: Path, roots: set[int]) -> None:
            self.dumped.append(target.name)
            marker.touch()

        child = python(
            "import sys, time, pathlib\n"
            f"end = time.monotonic() + {PATIENCE_SECONDS}\n"
            "while not pathlib.Path(sys.argv[1]).exists():\n"
            "    if time.monotonic() > end: sys.exit(7)\n"
            "    time.sleep(0.05)\n",
            str(marker),
        )
        self.assertEqual(self.run_watchdog(child, stall=0.3, dump=dump), 0)
        self.assertEqual(self.dumped[0], "stall-1.txt")

    def test_limit_gives_124(self) -> None:
        self.progress.write_text("2026-01-01T00:00:00Z\tDAEMON\t4242\n", encoding="utf-8")
        code = self.run_watchdog(python(f"import time; time.sleep({PATIENCE_SECONDS * 2})"), limit=1)
        self.assertEqual(code, 124)
        self.assertIn("limit.txt", self.dumped)
        self.assertEqual(len(self.killed), 1)
        self.assertIn(4242, self.killed[0])
        self.assertIn("\tLIMIT\n", self.progress.read_text(encoding="utf-8"))

    def test_only_descendants_belong(self) -> None:
        parents = {10: 1, 11: 10, 12: 11, 20: 1}
        self.assertTrue(watchdog.belongs_to(12, {10}, parents))
        self.assertFalse(watchdog.belongs_to(20, {10}, parents))
        self.assertFalse(watchdog.belongs_to(12, {10}, {}))


if __name__ == "__main__":
    unittest.main()
