#!/usr/bin/env python3
"""Download the pinned conda-forge archives of the Windows CI job and check every hash (ADR-0244).

Usage: fetch-conda-packages.py <lock file> <output dir> --explicit <file>. Standard library only.

Only the archives of the lock file are downloaded, from one fixed HTTPS host. Every archive is hashed before it is used,
also when it was already there (the CI cache is not trusted). The explicit file that conda installs from offline lists
checked local archives only.

Exit status: 0 ok, 1 download or hash failure, 2 usage or lock file error.
"""

from __future__ import annotations

import argparse
import hashlib
import re
import sys
import urllib.request
from dataclasses import dataclass
from pathlib import Path

BASE_URL = "https://conda.anaconda.org/conda-forge"
TIMEOUT_SECONDS = 60
ATTEMPTS = 3
MAX_BYTES = 100 * 1024 * 1024
CHUNK = 64 * 1024

LINE = re.compile(r"(win-64|noarch)/([A-Za-z0-9_][A-Za-z0-9._-]*\.conda) ([0-9a-f]{64})")


@dataclass(frozen=True)
class Package:
    subdir: str
    filename: str
    sha256: str

    @property
    def url(self) -> str:
        return f"{BASE_URL}/{self.subdir}/{self.filename}"


class FetchError(Exception):
    pass


def parse_lock(text: str) -> list[Package]:
    """The packages of a lock file; ValueError for any line that is not exactly '<subdir>/<file>.conda <sha256>'."""
    packages: list[Package] = []
    seen: set[str] = set()
    for number, line in enumerate(text.splitlines(), 1):
        if not line or line.startswith("#"):
            continue
        match = LINE.fullmatch(line)
        if not match:
            raise ValueError(f"line {number}: expected '<win-64|noarch>/<name>.conda <sha256>'")
        package = Package(*match.groups())
        # File names must be unique across both subdirs: conda's package cache is flat.
        if package.filename in seen:
            raise ValueError(f"line {number}: duplicate package {package.filename}")
        seen.add(package.filename)
        packages.append(package)
    if not packages:
        raise ValueError("the lock file lists no package")
    return packages


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(CHUNK):
            digest.update(chunk)
    return digest.hexdigest()


def download(package: Package, part: Path, opener) -> None:
    """One attempt: writes the response to [part] and checks size and hash."""
    digest = hashlib.sha256()
    size = 0
    with opener(package.url, timeout=TIMEOUT_SECONDS) as response, part.open("wb") as out:
        while chunk := response.read(CHUNK):
            size += len(chunk)
            if size > MAX_BYTES:
                raise FetchError(f"{package.filename}: larger than {MAX_BYTES} bytes")
            digest.update(chunk)
            out.write(chunk)
    if digest.hexdigest() != package.sha256:
        raise FetchError(f"{package.filename}: sha256 mismatch: {digest.hexdigest()}")


def fetch(package: Package, outdir: Path, opener=urllib.request.urlopen) -> Path:
    """The checked archive below [outdir]; downloaded only when missing or wrong. FetchError leaves no file behind."""
    target = outdir / package.subdir / package.filename
    if target.is_file():
        if sha256_of(target) == package.sha256:
            return target
        print(f"{package.filename}: cached file has the wrong hash, downloading again")
        target.unlink()
    target.parent.mkdir(parents=True, exist_ok=True)
    part = target.with_name(target.name + ".part")
    failure = ""
    for attempt in range(1, ATTEMPTS + 1):
        try:
            download(package, part, opener)
            part.replace(target)
            return target
        except (OSError, FetchError) as e:
            failure = str(e)
            print(f"{package.filename}: attempt {attempt} failed: {failure}")
        finally:
            part.unlink(missing_ok=True)
    raise FetchError(f"{package.filename}: {failure}")


def main(argv: list[str], opener=urllib.request.urlopen) -> int:
    parser = argparse.ArgumentParser(prog="fetch-conda-packages.py")
    parser.add_argument("lock", type=Path)
    parser.add_argument("outdir", type=Path)
    parser.add_argument("--explicit", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        packages = parse_lock(args.lock.read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        print(f"::error::{args.lock}: {e}", file=sys.stderr)
        return 2
    outdir = args.outdir.resolve()
    try:
        archives = [fetch(package, outdir, opener) for package in packages]
    except (OSError, FetchError) as e:
        print(f"::error::{e}", file=sys.stderr)
        return 1
    args.explicit.parent.mkdir(parents=True, exist_ok=True)
    args.explicit.write_text("@EXPLICIT\n" + "".join(a.as_uri() + "\n" for a in archives), encoding="utf-8")
    print(f"{len(archives)} archives checked, listed in {args.explicit}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
