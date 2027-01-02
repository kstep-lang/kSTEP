#!/usr/bin/env python3
"""Self-test for scripts/release/bundle-windows-natives.py with fake DLLs and packages, without network.

Run: python3 -m unittest discover -s scripts/ci -p 'test_*.py'
"""

from __future__ import annotations

import hashlib
import importlib.util
import io
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
_SPEC = importlib.util.spec_from_file_location("bundler", REPO / "scripts" / "release" / "bundle-windows-natives.py")
bundler = importlib.util.module_from_spec(_SPEC)
sys.modules["bundler"] = bundler  # dataclasses looks the module up
_SPEC.loader.exec_module(bundler)

MACOS_LICENCES = REPO / "kstep-desktop" / "packaging" / "macos" / "licenses"
WINDOWS_TSV = REPO / "kstep-desktop" / "packaging" / "windows" / "native-licenses.tsv"
LOCK = REPO / "scripts" / "ci" / "occt-windows-x64.lock"
SOURCE_SHA = "c" * 64


def make_pe(imports, delay=(), machine: int = 0x8664) -> bytes:
    """A minimal PE32+ image with one section that holds the import and delay import tables."""
    base, raw = 0x1000, 0x200
    imports, delay = list(imports), list(delay)
    import_size = 20 * (len(imports) + 1)
    delay_size = 32 * (len(delay) + 1)
    names = b""
    offsets = []
    for name in imports + delay:
        offsets.append(base + import_size + delay_size + len(names))
        names += name.encode("ascii") + b"\0"
    body = b"".join(struct.pack("<5I", 1, 0, 0, offsets[i], 1) for i in range(len(imports))) + bytes(20)
    body += b"".join(
        struct.pack("<8I", 1, offsets[len(imports) + i], 0, 0, 0, 0, 0, 0) for i in range(len(delay))
    ) + bytes(32)
    body += names

    optional = bytearray(240)
    struct.pack_into("<H", optional, 0, 0x20B)
    struct.pack_into("<I", optional, 108, 16)
    struct.pack_into("<II", optional, 112 + 8, base, import_size)
    if delay:
        struct.pack_into("<II", optional, 112 + 8 * 13, base + import_size, delay_size)
    section = struct.pack("<8sIIIIIIHHI", b".rdata", len(body), base, len(body), raw, 0, 0, 0, 0, 0x40000040)
    head = bytearray(0x40)
    head[:2] = b"MZ"
    struct.pack_into("<I", head, 0x3C, 0x40)
    head += b"PE\0\0" + struct.pack("<HHIIIHH", machine, 1, 0, 0, 0, len(optional), 0x2022) + optional + section
    return bytes(head).ljust(raw, b"\0") + body


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def fake_package(root: Path, name: str, dlls=None, licence: str = "MIT", texts=("LICENSE",), recipe: str = "") -> str:
    """An extracted conda package below [root]; returns the file name of its archive."""
    stem = f"{name}-1.0-h0_0"
    directory = root / stem
    (directory / "info" / "licenses").mkdir(parents=True)
    (directory / "info" / "recipe").mkdir()
    paths = []
    for dll, data in (dlls or {}).items():
        target = directory / "Library" / "bin" / dll
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
        paths.append({"_path": f"Library/bin/{dll}", "sha256": sha(data), "size_in_bytes": len(data)})
    # A copy outside Library/bin, as libzlib and the MSVC packages have: it must be ignored.
    paths.append({"_path": "root.dll", "sha256": "0" * 64})
    (directory / "info" / "paths.json").write_text(json.dumps({"paths": paths, "paths_version": 1}))
    (directory / "info" / "index.json").write_text(json.dumps({"name": name, "version": "1.0", "license": licence}))
    about = {"extra": {"remote_url": f"https://example.org/{name}-feedstock", "sha": "abc"}}
    (directory / "info" / "about.json").write_text(json.dumps(about))
    for text in texts:
        target = directory / "info" / "licenses" / text
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(f"licence of {name}\n")
    (directory / "info" / "recipe" / "meta.yaml").write_text(recipe or f"name: {name}\n")
    return stem + ".conda"


def row(package, conda="MIT", spdx=None, texts="pkg:LICENSE", static="-", redistribution="ok", sources="-", note="-"):
    return "\t".join(
        [package, package.upper(), conda, spdx or conda, texts, static, redistribution, sources, note]
    )


class Fixture:
    """Two bridges, three packages with DLLs, one statically linked and one header-only package."""

    def __init__(self, root: Path):
        self.root = root
        self.packages = root / "packages"
        self.packages.mkdir()
        runtime = ["KERNEL32.dll", "api-ms-win-crt-heap-l1-1-0.dll", "VCRUNTIME140.dll", "MSVCP140.dll"]
        recipe = f"source:\n  sha256: {SOURCE_SHA}\n"
        archives = [
            fake_package(
                self.packages, "occt", {
                    "TKernel.dll": make_pe(["zlib.dll"] + runtime),
                    "TKMath.dll": make_pe(["TKernel.dll"], delay=["img.dll"]),
                    "Unused.dll": make_pe([]),
                }, licence="LGPL-2.1-only", texts=("LICENSE",), recipe=recipe,
            ),
            fake_package(self.packages, "libzlib", {"zlib.dll": make_pe(runtime)}, licence="Zlib"),
            fake_package(self.packages, "img", {"img.dll": make_pe(["zlib.dll"])}),
            fake_package(self.packages, "jxrlib", {}, licence="BSD-2-Clause"),
            fake_package(self.packages, "eigen", {}, licence="MPL-2.0", recipe=recipe),
        ]
        self.lock = root / "lock"
        self.lock.write_text("".join(f"win-64/{a} {'d' * 64}\n" for a in archives))
        source = f"https://example.org/src.tar.gz|{SOURCE_SHA}"
        self.rows = {
            "occt": row("occt", "LGPL-2.1-only", texts="pkg:LICENSE;repo:OCCT_LGPL_EXCEPTION.txt", sources=source),
            "libzlib": row("libzlib", "Zlib"),
            "img": row("img", static="jxrlib"),
            "jxrlib": row("jxrlib", "BSD-2-Clause"),
            "eigen": row("eigen", "MPL-2.0", sources=source),
            "kstep-occt-bridge": row("kstep-occt-bridge", "-", "Apache-2.0", texts="repo:Apache-2.0.txt"),
            "kstep-planegcs-bridge": row(
                "kstep-planegcs-bridge", "-", "Apache-2.0", texts="repo:Apache-2.0.txt", static="eigen"
            ),
        }
        self.occt = root / "built-occt.dll"
        self.occt.write_bytes(make_pe(["TKMath.dll", "TKernel.dll", "vcruntime140_1.dll"]))
        self.gcs = root / "built-gcs.dll"
        self.gcs.write_bytes(make_pe(["KERNEL32.dll", "VCRUNTIME140.dll"]))
        self.offer = root / "offer.txt"
        self.offer.write_text("offer @VERSION@\n@SOURCES@\n")
        self.licences = root / "native-licenses.tsv"

    def run(self, out: str = "out", extra=(), rows=None):
        self.licences.write_text("".join(line + "\n" for line in (rows or self.rows).values()))
        stdout, stderr = io.StringIO(), io.StringIO()
        with redirect_stdout(stdout), redirect_stderr(stderr):
            code = bundler.main([
                "--occt-bridge", str(self.occt), "--planegcs-bridge", str(self.gcs), "--packages", str(self.packages),
                "--lock", str(self.lock), "--licences", str(self.licences), "--licence-dir", str(MACOS_LICENCES),
                "--offer", str(self.offer), "--version", "1.2.3", "--out", str(self.root / out), *extra,
            ])
        return code, stdout.getvalue(), stderr.getvalue()

    def package_dir(self, name: str) -> Path:
        return self.packages / f"{name}-1.0-h0_0"


def tree(root: Path) -> dict[str, bytes]:
    return {p.relative_to(root).as_posix(): p.read_bytes() for p in sorted(root.rglob("*")) if p.is_file()}


class Case(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name).resolve()
        self.fx = Fixture(self.dir)

    def fails(self, message: str, code: int = 1, **kw) -> str:
        actual, _, stderr = self.fx.run(**kw)
        self.assertEqual(actual, code, stderr)
        self.assertIn(message, stderr)
        self.assertFalse((self.dir / "out").exists())
        self.assertFalse((self.dir / "out.part").exists())
        return stderr


class PeTest(unittest.TestCase):
    def test_imports_and_delay_imports(self):
        data = make_pe(["a.dll", "b.dll", "A.dll"], delay=["c.dll"])
        self.assertEqual(bundler.pe_imports(data), ["a.dll", "b.dll", "c.dll"])

    def refused(self, data: bytes) -> None:
        with self.assertRaises(bundler.BundleError):
            bundler.pe_imports(data)

    def test_truncated(self):
        data = make_pe(["a.dll"])
        for length in (0, 1, 0x40, 0x50, 0x100, 0x200, len(data) - 1):
            self.refused(data[:length])

    def test_32_bit(self):
        self.refused(make_pe(["a.dll"], machine=0x14C))

    def test_offsets_outside(self):
        data = bytearray(make_pe(["a.dll"]))
        struct.pack_into("<I", data, 0x3C, 0x7FFFFFFF)
        self.refused(bytes(data))
        data = bytearray(make_pe(["a.dll"]))
        struct.pack_into("<I", data, 0x40 + 24 + 112 + 8, 0x999999)  # import directory address
        self.refused(bytes(data))
        data = bytearray(make_pe(["a.dll"]))
        struct.pack_into("<I", data, 0x200 + 12, 0x999999)  # name address of the first descriptor
        self.refused(bytes(data))

    def test_strange_name(self):
        self.refused(make_pe(["..\\evil.dll"]))


class BundleTest(Case):
    def test_bundle(self):
        code, stdout, stderr = self.fx.run()
        self.assertEqual(code, 0, stderr)
        self.assertIn("bundled=6", stdout)
        self.assertIn("unresolved=-", stdout)
        self.assertIn("::warning::", stdout)  # not 53
        native = self.dir / "out" / "native"
        self.assertEqual(
            sorted(p.name for p in native.iterdir()),
            ["TKMath.dll", "TKernel.dll", "img.dll", "kstep-natives.tsv", "kstep_occt_bridge.dll",
             "kstep_planegcs_bridge.dll", "zlib.dll"],
        )
        manifest = (native / "kstep-natives.tsv").read_bytes()
        self.assertNotIn(b"\r", manifest)
        lines = manifest.decode("ascii").splitlines()
        self.assertEqual(lines[:4], [
            "# kstep-natives 1 windows-x86-64", "runtime\tvcruntime140.dll", "runtime\tvcruntime140_1.dll",
            "runtime\tmsvcp140.dll",
        ])
        libraries = [line.split("\t") for line in lines[4:]]
        order = [cells[1] for cells in libraries]
        self.assertEqual(order, [
            "kstep_planegcs_bridge.dll", "zlib.dll", "img.dll", "TKernel.dll", "TKMath.dll", "kstep_occt_bridge.dll",
        ])
        needs = {cells[1]: cells[5] for cells in libraries}
        self.assertEqual(needs["TKMath.dll"], "img.dll;TKernel.dll")  # the delay import counts
        self.assertEqual(needs["kstep_planegcs_bridge.dll"], "-")
        for cells in libraries:
            data = (native / cells[1]).read_bytes()
            self.assertEqual((cells[2], cells[3]), (str(len(data)), sha(data)))

        licenses = self.dir / "out" / "licenses"
        notices = (licenses / "THIRD-PARTY-NOTICES.txt").read_text()
        for expected in ("JXRLIB 1.0", "Compiled into the files of: img", "EIGEN 1.0", "abc", "TKernel.dll"):
            self.assertIn(expected, notices)
        offer = (licenses / "SOURCE-OFFER.txt").read_text()
        self.assertIn("offer 1.2.3", offer)
        self.assertIn(SOURCE_SHA, offer)
        self.assertNotIn("LIBZLIB", offer)
        self.assertTrue((licenses / "recipes" / "occt" / "meta.yaml").is_file())
        self.assertTrue((licenses / "recipes" / "eigen" / "meta.yaml").is_file())
        self.assertFalse((licenses / "recipes" / "img").exists())
        self.assertTrue((licenses / "occt" / "OCCT_LGPL_EXCEPTION.txt").is_file())
        self.assertTrue((licenses / "jxrlib" / "LICENSE").is_file())
        self.assertTrue((licenses / "native-licenses.tsv").is_file())

    def test_two_runs_are_identical(self):
        self.assertEqual(self.fx.run("one")[0], 0)
        self.assertEqual(self.fx.run("two")[0], 0)
        self.assertEqual(tree(self.dir / "one"), tree(self.dir / "two"))

    def test_crlf_licence_manifest(self):
        self.assertEqual(
            bundler.parse_licences("".join(r + "\r\n" for r in self.fx.rows.values())).keys(), self.fx.rows.keys()
        )

    def test_unknown_import(self):
        self.fx.gcs.write_bytes(make_pe(["msvcp140_atomic_wait_x.dll"]))
        self.assertIn("kstep_planegcs_bridge.dll imports", self.fails("neither part of Windows"))

    def test_import_from_a_forbidden_package(self):
        archive = fake_package(self.fx.packages, "vc14_runtime", {"concrt140.dll": make_pe([])})
        with self.fx.lock.open("a") as stream:
            stream.write(f"win-64/{archive} {'d' * 64}\n")
        self.fx.gcs.write_bytes(make_pe(["concrt140.dll"]))
        self.fails("which is not bundled")

    def test_cycle(self):
        directory = self.fx.package_dir("libzlib")
        shutil.rmtree(directory)
        fake_package(self.fx.packages, "libzlib", {"zlib.dll": make_pe(["img.dll"])}, licence="Zlib")
        self.fails("cycle")

    def test_duplicate_dll(self):
        archive = fake_package(self.fx.packages, "other", {"ZLIB.dll": make_pe([])})
        with self.fx.lock.open("a") as stream:
            stream.write(f"win-64/{archive} {'d' * 64}\n")
        self.fails("duplicate DLL")

    def test_hash_differs_from_paths_json(self):
        with (self.fx.package_dir("libzlib") / "Library" / "bin" / "zlib.dll").open("ab") as stream:
            stream.write(b"x")
        self.fails("does not have the sha256")

    def test_package_not_in_the_lock(self):
        lines = [x for x in self.fx.lock.read_text().splitlines() if "libzlib" not in x]
        self.fx.lock.write_text("\n".join(lines) + "\n")
        self.fails("neither part of Windows nor in any package")

    def test_package_not_extracted(self):
        shutil.rmtree(self.fx.package_dir("jxrlib"))
        self.fails("extracted package missing")

    def test_dll_without_a_licence_row(self):
        del self.fx.rows["libzlib"]
        self.fails("libzlib: no row in the licence manifest")

    def test_static_part_without_a_licence_row(self):
        del self.fx.rows["jxrlib"]
        self.fails("jxrlib: no row")

    def test_changed_conda_licence(self):
        self.fx.rows["libzlib"] = row("libzlib", "MIT")
        self.fails("conda licence is 'Zlib'")

    def test_missing_text(self):
        (self.fx.package_dir("img") / "info" / "licenses" / "LICENSE").unlink()
        self.fails("licence text missing: pkg:LICENSE")

    def test_text_reference_leaving_the_directory(self):
        self.fx.rows["img"] = row("img", texts="pkg:../index.json", static="jxrlib")
        self.fails("unusable text reference")

    def test_gpl_only(self):
        self.fx.rows["img"] = row("img", spdx="GPL-3.0-only", static="jxrlib")
        self.fails("must not be bundled")

    def test_source_hash_not_in_the_recipe(self):
        (self.fx.package_dir("occt") / "info" / "recipe" / "meta.yaml").write_text("name: occt\n")
        self.fails("is not in the build recipe")

    def test_copyleft_without_source(self):
        self.fx.rows["eigen"] = row("eigen", "MPL-2.0")
        self.fails("copyleft licence without a source")

    def test_require_distributable(self):
        self.fx.rows["libzlib"] = row("libzlib", "Zlib", redistribution="unresolved")
        self.assertEqual(self.fx.run("allowed")[1].count("unresolved=libzlib"), 1)
        self.fails("not distributable", extra=["--require-distributable"])

    def test_all_findings_are_reported(self):
        del self.fx.rows["jxrlib"]
        self.fx.rows["libzlib"] = row("libzlib", "MIT")
        stderr = self.fails("jxrlib: no row")
        self.assertIn("libzlib: conda licence", stderr)

    def test_out_exists(self):
        (self.dir / "out").mkdir()
        code, _, stderr = self.fx.run()
        self.assertEqual(code, 2, stderr)
        self.assertEqual(list((self.dir / "out").iterdir()), [])

    def test_failure_while_writing_leaves_nothing(self):
        self.fx.offer.write_text("@UNKNOWN@\n")
        self.fails("unknown placeholder")


class RealDataTest(unittest.TestCase):
    def test_every_row_matches_the_lock(self):
        rows = bundler.parse_licences(WINDOWS_TSV.read_text(encoding="utf-8"))
        lock = bundler._lock_parser()(LOCK.read_text(encoding="utf-8"))
        names = {bundler.package_name(p.filename[: -len(".conda")]) for p in lock}
        bridges = set(bundler.BRIDGE_PACKAGES.values())
        self.assertEqual(len(rows), 26)
        self.assertEqual(set(rows) - names, bridges)
        for package, licence_row in rows.items():
            self.assertFalse(bundler.licence_denied(licence_row.spdx), package)
            for text in licence_row.texts:
                if text.startswith("repo:"):
                    self.assertTrue((MACOS_LICENCES / text[5:]).is_file(), text)
            for static in licence_row.static:
                self.assertIn(static, rows)
        self.assertEqual([p for p, r in rows.items() if r.redistribution != "ok"], ["vcomp14"])


class CopiesTest(unittest.TestCase):
    def test_the_two_kotlin_loaders_differ_in_the_package_line_only(self):
        def body(path: str) -> list[str]:
            lines = (REPO / path).read_text(encoding="utf-8").splitlines()
            return [line for line in lines if not line.startswith("package ")]

        for name in ("WindowsNativeBundle.kt", "NativeExtractionDir.kt"):
            with self.subTest(name=name):
                self.assertEqual(
                    body(f"kstep-geometry/src/main/kotlin/dev/kstep/geometry/occt/{name}"),
                    body(f"kstep-constraints/src/main/kotlin/dev/kstep/constraints/planegcs/{name}"),
                )


EXPRESSIONS = (
    "MIT", "GPL-2.0-only", "GPL-2.0-only OR FTL", "GPL-2.0-or-later OR GPL-3.0-or-later", "(GPL-2.0-only) AND MIT",
    "GPL-2.0-only WITH Classpath-exception-2.0", "AGPL-3.0-only OR MIT", "SSPL-1.0", "LGPL-2.1-only",
    "MIT AND GPL-3.0-only", "(MIT OR GPL-2.0-only) AND BSD-3-Clause", "",
)

if os.name == "posix" and shutil.which("bash"):

    class PolicyParityTest(unittest.TestCase):
        def test_same_verdicts_as_licence_policy_sh(self):
            policy = REPO / "scripts" / "release" / "licence-policy.sh"
            for expression in EXPRESSIONS:
                shell = subprocess.run(
                    ["bash", "-c", '. "$1"; licence_denied "$2"', "bash", str(policy), expression], check=False
                )
                self.assertEqual(bundler.licence_denied(expression), shell.returncode == 0, repr(expression))


if __name__ == "__main__":
    unittest.main()
