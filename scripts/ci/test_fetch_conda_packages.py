#!/usr/bin/env python3
"""Self-test for fetch-conda-packages.py, without network. Run: python3 -m unittest discover -s scripts/ci -p 'test_*.py'"""

from __future__ import annotations

import hashlib
import importlib.util
import io
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location("fetcher", Path(__file__).with_name("fetch-conda-packages.py"))
fetcher = importlib.util.module_from_spec(_SPEC)
sys.modules["fetcher"] = fetcher  # dataclasses looks the module up
_SPEC.loader.exec_module(fetcher)

DATA = b"archive bytes"
SHA = hashlib.sha256(DATA).hexdigest()


class Opener:
    def __init__(self, *responses: object):
        self.responses = list(responses)
        self.urls: list[str] = []

    def __call__(self, url: str, timeout: float):
        self.urls.append(url)
        response = self.responses.pop(0) if len(self.responses) > 1 else self.responses[0]
        if isinstance(response, Exception):
            raise response
        return io.BytesIO(response)


class FetchTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self._tmp.name)
        self.package = fetcher.Package("win-64", "a-1.conda", SHA)
        self.target = self.dir / "out" / "win-64" / "a-1.conda"

    def tearDown(self):
        self._tmp.cleanup()

    def fetch(self, opener: Opener) -> Path:
        with redirect_stdout(io.StringIO()):
            return fetcher.fetch(self.package, self.dir / "out", opener)

    def leftovers(self) -> list[str]:
        return [p.name for p in (self.dir / "out").rglob("*") if p.is_file()]

    def test_success_from_the_fixed_host(self):
        opener = Opener(DATA)
        self.assertEqual(self.fetch(opener).read_bytes(), DATA)
        self.assertEqual(opener.urls, ["https://conda.anaconda.org/conda-forge/win-64/a-1.conda"])
        self.assertEqual(self.leftovers(), ["a-1.conda"])

    def test_wrong_hash_leaves_nothing_behind(self):
        opener = Opener(b"something else")
        with self.assertRaises(fetcher.FetchError):
            self.fetch(opener)
        self.assertEqual(len(opener.urls), fetcher.ATTEMPTS)
        self.assertEqual(self.leftovers(), [])

    def test_network_error_is_retried(self):
        opener = Opener(OSError("reset"), DATA)
        self.assertEqual(self.fetch(opener).read_bytes(), DATA)

    def test_good_cache_is_not_downloaded_again(self):
        self.fetch(Opener(DATA))
        opener = Opener(OSError("must not be called"))
        self.fetch(opener)
        self.assertEqual(opener.urls, [])

    def test_manipulated_cache_is_downloaded_again(self):
        self.target.parent.mkdir(parents=True)
        self.target.write_bytes(b"manipulated")
        opener = Opener(DATA)
        self.assertEqual(self.fetch(opener).read_bytes(), DATA)
        self.assertEqual(len(opener.urls), 1)

    def test_manipulated_cache_is_not_kept_when_the_download_fails(self):
        self.target.parent.mkdir(parents=True)
        self.target.write_bytes(b"manipulated")
        with self.assertRaises(fetcher.FetchError):
            self.fetch(Opener(OSError("offline")))
        self.assertEqual(self.leftovers(), [])

    def test_too_large_response(self):
        limit = fetcher.MAX_BYTES
        fetcher.MAX_BYTES = 4
        try:
            with self.assertRaisesRegex(fetcher.FetchError, "larger than"):
                self.fetch(Opener(DATA))
        finally:
            fetcher.MAX_BYTES = limit
        self.assertEqual(self.leftovers(), [])

    def test_lock_rejects_bad_lines(self):
        good = f"win-64/a-1.conda {SHA}\n"
        self.assertEqual(len(fetcher.parse_lock("# c\n" + good + f"noarch/b-1.conda {SHA}\n")), 2)
        for bad in (
            f"win-64/../a.conda {SHA}\n",
            f"win-64/..conda {SHA}\n",
            f"linux-64/a-1.conda {SHA}\n",
            f"win-64/a-1.tar.bz2 {SHA}\n",
            "win-64/a-1.conda abc\n",
            f"https://evil.example/a-1.conda {SHA}\n",
            good + good,
            good + f"noarch/a-1.conda {SHA}\n",
            "",
            "# only a comment\n",
        ):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                fetcher.parse_lock(bad)

    def test_main_writes_the_explicit_file_from_checked_archives(self):
        lock = self.dir / "x.lock"
        lock.write_text(f"win-64/a-1.conda {SHA}\n")
        explicit = self.dir / "sub" / "explicit.txt"
        args = [str(lock), str(self.dir / "out"), "--explicit", str(explicit)]
        with redirect_stdout(io.StringIO()):
            self.assertEqual(fetcher.main(args, Opener(DATA)), 0)
        lines = explicit.read_text().splitlines()
        self.assertEqual(lines[0], "@EXPLICIT")
        self.assertTrue(lines[1].startswith("file://") and lines[1].endswith("/out/win-64/a-1.conda"))

    def test_main_exit_codes_and_no_explicit_file_on_failure(self):
        lock = self.dir / "x.lock"
        explicit = self.dir / "explicit.txt"
        args = [str(lock), str(self.dir / "out"), "--explicit", str(explicit)]
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            lock.write_text("")
            self.assertEqual(fetcher.main(args, Opener(DATA)), 2)
            lock.write_text(f"win-64/a-1.conda {SHA}\n")
            self.assertEqual(fetcher.main(args, Opener(b"wrong")), 1)
        self.assertFalse(explicit.exists())

    def test_real_lock_file(self):
        lock = Path(__file__).with_name("occt-windows-x64.lock")
        self.assertEqual(len(fetcher.parse_lock(lock.read_text(encoding="utf-8"))), 43)


if __name__ == "__main__":
    unittest.main()
