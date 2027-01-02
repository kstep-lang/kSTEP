#!/usr/bin/env python3
"""Build the native folder of kSTEP for Windows x64 from the pinned conda-forge packages (ADR-0245).

Usage: bundle-windows-natives.py --occt-bridge F --planegcs-bridge F --packages DIR --lock F --licences F
           --licence-dir DIR --offer F --version X.Y.Z --out DIR [--require-distributable]

Starts from the two bridge DLLs, follows their PE imports through the extracted packages, and writes

    <out>/native/      the DLLs and kstep-natives.tsv (load order, sizes, SHA-256)
    <out>/licenses/    licence texts, notices, source offer, build recipes of the copyleft packages

`--packages` holds one extracted package directory per archive of the lock file, named like the archive without
`.conda`. Nothing is downloaded, nothing of the result is published. Standard library only, Python 3.9 or newer.

Exit status: 0 ok, 1 violation, 2 usage error. Prints KEY=VALUE lines (bundled=, unresolved=).
"""

from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import re
import shutil
import struct
import sys
from dataclasses import dataclass
from pathlib import Path

HEADER = "# kstep-natives 1 windows-x86-64"
MANIFEST_NAME = "kstep-natives.tsv"
EXPECTED_BUNDLED = 53

# Provided by Windows itself, never bundled (the api-ms-win-* sets are matched by prefix).
SYSTEM_DLLS: frozenset[str] = frozenset(
    {"advapi32.dll", "kernel32.dll", "user32.dll", "winmm.dll", "ws2_32.dll", "wsock32.dll"}
)
SYSTEM_PREFIX = "api-ms-win-"
# Taken from <java.home>\bin, never bundled. In load order.
JAVA_RUNTIME_DLLS = ("vcruntime140.dll", "vcruntime140_1.dll", "msvcp140.dll")
# No import may resolve into these: their content is either part of Windows or of the JDK.
FORBIDDEN_PACKAGES = frozenset({"ucrt", "vc14_runtime"})

OCCT_BRIDGE = "kstep_occt_bridge.dll"
PLANEGCS_BRIDGE = "kstep_planegcs_bridge.dll"
BRIDGE_PACKAGES = {OCCT_BRIDGE: "kstep-occt-bridge", PLANEGCS_BRIDGE: "kstep-planegcs-bridge"}

MAX_PE_BYTES = 200 * 1024 * 1024
MAX_SECTIONS = 96
MAX_IMPORTS = 4096
MAX_NAME = 128
DLL_NAME = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.+-]{0,127}")
MANIFEST_DLL_NAME = re.compile(r"[A-Za-z0-9_.-]{1,80}\.dll")
VERSION = re.compile(r"[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?")
SHA256 = re.compile(r"[0-9a-f]{64}")
COPYLEFT = re.compile(r"(^|[ (])(A?GPL|LGPL|MPL|SSPL)-|FreeImage")
COLUMNS = 9


class BundleError(Exception):
    pass


@dataclass(frozen=True)
class PackageDll:
    name: str
    package: str
    path: Path
    sha256: str


@dataclass(frozen=True)
class LicenceRow:
    package: str
    component: str
    conda_licence: str
    spdx: str
    texts: tuple[str, ...]
    static: tuple[str, ...]
    redistribution: str
    sources: tuple[tuple[str, str], ...]
    note: str


@dataclass(frozen=True)
class Item:
    name: str
    source: Path
    package: str
    needs: tuple[str, ...]
    # Hash the source must have: from the package metadata, or computed when the bridge is read.
    sha256: str = ""


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(64 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


# --- PE ---------------------------------------------------------------------------------------------------------------


def _unpack(data: bytes, fmt: str, offset: int):
    size = struct.calcsize(fmt)
    if offset < 0 or offset + size > len(data):
        raise BundleError(f"not a usable PE file: offset {offset} outside the file")
    return struct.unpack_from(fmt, data, offset)


def pe_imports(data: bytes) -> list[str]:
    """Names of the DLLs a PE32+ x64 image imports, delay-load imports included, in file order without duplicates."""
    if len(data) > MAX_PE_BYTES:
        raise BundleError("not a usable PE file: too large")
    if data[:2] != b"MZ":
        raise BundleError("not a usable PE file: no MZ header")
    (pe,) = _unpack(data, "<I", 0x3C)
    if data[pe : pe + 4] != b"PE\0\0":
        raise BundleError("not a usable PE file: no PE signature")
    machine, sections = _unpack(data, "<HH", pe + 4)
    (optional_size,) = _unpack(data, "<H", pe + 20)
    optional = pe + 24
    (magic,) = _unpack(data, "<H", optional)
    if machine != 0x8664 or magic != 0x20B:
        raise BundleError(f"not a usable PE file: not x64 PE32+ (machine 0x{machine:04x}, magic 0x{magic:04x})")
    if not 0 < sections <= MAX_SECTIONS:
        raise BundleError("not a usable PE file: implausible number of sections")
    (directories,) = _unpack(data, "<I", optional + 108)
    table = []
    for i in range(sections):
        _, address, raw_size, raw = _unpack(data, "<IIII", optional + optional_size + 40 * i + 8)
        table.append((address, raw_size, raw))

    def offset_of(rva: int) -> int:
        for address, raw_size, raw in table:
            if address <= rva < address + raw_size:
                return raw + (rva - address)
        raise BundleError(f"not a usable PE file: address 0x{rva:x} is in no section")

    def name_at(rva: int) -> str:
        start = offset_of(rva)
        end = data.find(b"\0", start, start + MAX_NAME + 1)
        if start >= len(data) or end < 0:
            raise BundleError("not a usable PE file: unterminated import name")
        name = data[start:end].decode("ascii", errors="replace")
        if not DLL_NAME.fullmatch(name):
            raise BundleError(f"not a usable PE file: strange import name {name!r}")
        return name

    names: list[str] = []

    def walk(index: int, entry: int, name_field: int, delay: bool) -> None:
        if directories <= index:
            return
        (rva,) = _unpack(data, "<I", optional + 112 + 8 * index)
        if rva == 0:
            return
        start = offset_of(rva)
        for i in range(MAX_IMPORTS):
            fields = _unpack(data, f"<{entry // 4}I", start + entry * i)
            if not any(fields):
                return
            if delay and not fields[0] & 1:
                raise BundleError("not a usable PE file: delay import with absolute addresses")
            name = name_at(fields[name_field])
            if name.lower() not in (n.lower() for n in names):
                names.append(name)
        raise BundleError("not a usable PE file: unterminated import table")

    walk(1, 20, 3, False)
    walk(13, 32, 1, True)
    return names


# --- packages ---------------------------------------------------------------------------------------------------------


def package_name(stem: str) -> str:
    return stem.rsplit("-", 2)[0]


def _lock_parser():
    """parse_lock of fetch-conda-packages.py: one definition of the format."""
    path = Path(__file__).resolve().parent.parent / "ci" / "fetch-conda-packages.py"
    spec = importlib.util.spec_from_file_location("fetch_conda", path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module  # dataclasses looks the module up
    spec.loader.exec_module(module)
    return module.parse_lock


def package_dirs(packages: Path, lock: list) -> dict[str, Path]:
    """Package name -> extracted directory, for every archive of the lock file."""
    out: dict[str, Path] = {}
    for entry in lock:
        stem = entry.filename[: -len(".conda")]
        name = package_name(stem)
        directory = packages / stem
        if name in out:
            raise BundleError(f"the lock file lists the package {name} twice")
        if not directory.is_dir():
            raise BundleError(f"extracted package missing: {directory}")
        out[name] = directory
    return out


def _json(path: Path) -> dict:
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        raise BundleError(f"cannot read {path}: {e}") from e
    if not isinstance(value, dict):
        raise BundleError(f"{path}: not a JSON object")
    return value


def index_packages(packages: Path, lock: list) -> dict[str, PackageDll]:
    """Lower-cased DLL name -> DLL, only `Library/bin/*.dll` as listed in info/paths.json."""
    index: dict[str, PackageDll] = {}
    for package, directory in package_dirs(packages, lock).items():
        for entry in _json(directory / "info" / "paths.json").get("paths", []):
            parts = str(entry.get("_path", "")).split("/")
            if len(parts) != 3 or parts[:2] != ["Library", "bin"] or not parts[2].lower().endswith(".dll"):
                continue
            name = parts[2]
            if not DLL_NAME.fullmatch(name):
                raise BundleError(f"{package}: strange DLL name {name!r}")
            digest = str(entry.get("sha256", ""))
            if not SHA256.fullmatch(digest):
                raise BundleError(f"{package}: no sha256 for {name} in paths.json")
            other = index.get(name.lower())
            if other is not None:
                raise BundleError(f"duplicate DLL {name} in the packages {other.package} and {package}")
            index[name.lower()] = PackageDll(name, package, directory / "Library" / "bin" / name, digest)
    return index


def _read_dll(path: Path) -> bytes:
    if path.is_symlink() or not path.is_file():
        raise BundleError(f"not a regular file: {path}")
    if path.stat().st_size > MAX_PE_BYTES:
        raise BundleError(f"too large: {path}")
    return path.read_bytes()


def closure(bridges: dict[str, Path], index: dict[str, PackageDll]) -> tuple[list[Item], list[str]]:
    """Every DLL the bridges need, transitively, and the Java runtime DLLs that are imported anywhere."""
    items: dict[str, Item] = {}
    runtime: set[str] = set()
    todo: list[tuple[str, Path, str, str]] = [
        (name, path, BRIDGE_PACKAGES[name], "") for name, path in sorted(bridges.items())
    ]
    queued = {name.lower() for name in bridges}
    while todo:
        name, path, package, expected = todo.pop(0)
        data = _read_dll(path)
        digest = hashlib.sha256(data).hexdigest()
        if expected and digest != expected:
            raise BundleError(f"{name}: the file of {package} does not have the sha256 of paths.json")
        try:
            imports = pe_imports(data)
        except BundleError as e:
            raise BundleError(f"{name}: {e}") from e
        needs: set[str] = set()
        for imported in imports:
            key = imported.lower()
            if key in SYSTEM_DLLS or key.startswith(SYSTEM_PREFIX):
                continue
            if key in JAVA_RUNTIME_DLLS:
                runtime.add(key)
                continue
            dll = index.get(key)
            if dll is None:
                raise BundleError(f"{name} imports {imported}, which is neither part of Windows nor in any package")
            if dll.package in FORBIDDEN_PACKAGES:
                raise BundleError(f"{name} imports {imported} from the package {dll.package}, which is not bundled")
            needs.add(dll.name)
            if key not in queued:
                queued.add(key)
                todo.append((dll.name, dll.path, dll.package, dll.sha256))
        items[name] = Item(name, path, package, tuple(sorted(needs, key=str.lower)), digest)
    return list(items.values()), sorted(runtime)


def load_order(items: list[Item]) -> list[Item]:
    """Dependencies first (Kahn); among the ready ones the smallest lower-cased name."""
    by_name = {item.name: item for item in items}
    done: set[str] = set()
    order: list[Item] = []
    while len(order) < len(items):
        ready = [n for n, i in by_name.items() if n not in done and all(d in done for d in i.needs)]
        if not ready:
            left = sorted(n for n in by_name if n not in done)
            raise BundleError(f"the imports form a cycle or name a missing library: {', '.join(left)}")
        first = min(ready, key=str.lower)
        done.add(first)
        order.append(by_name[first])
    return order


# --- licences ---------------------------------------------------------------------------------------------------------


def _list(cell: str) -> tuple[str, ...]:
    return () if cell == "-" else tuple(part for part in cell.split(";") if part)


def parse_licences(text: str) -> dict[str, LicenceRow]:
    rows: dict[str, LicenceRow] = {}
    for number, line in enumerate(text.splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        cells = line.split("\t")
        if len(cells) != COLUMNS or not all(cells):
            raise BundleError(f"licence manifest line {number}: expected {COLUMNS} tab-separated cells")
        package, component, conda_licence, spdx, texts, static, redistribution, sources, note = cells
        if not re.fullmatch(r"[a-z0-9][a-z0-9._-]*", package):
            raise BundleError(f"licence manifest line {number}: strange package name {package!r}")
        if package in rows:
            raise BundleError(f"licence manifest line {number}: {package} is listed twice")
        if redistribution not in ("ok", "unresolved"):
            raise BundleError(f"licence manifest line {number}: redistribution must be ok or unresolved")
        pairs = []
        for source in _list(sources):
            url, _, digest = source.partition("|")
            if not url.startswith(("https://", "http://")) or not SHA256.fullmatch(digest):
                raise BundleError(f"licence manifest line {number}: a source must be '<url>|<sha256>'")
            pairs.append((url, digest))
        rows[package] = LicenceRow(
            package, component, conda_licence, spdx, _list(texts), _list(static), redistribution, tuple(pairs), note
        )
    return rows


def licence_denied(expression: str) -> bool:
    """The rule of licence-policy.sh: AGPL/SSPL never, GPL only with an exception or a non-GPL alternative."""
    text = re.sub(r"[()]", " ", expression)
    if re.search(r"(^| )(AGPL|SSPL)-", text):
        return True
    if not text:
        return False
    for part in text.split(" AND "):
        choices = (a.strip(" ") for a in part.split(" OR "))
        if not any(a and (not a.startswith("GPL-") or " WITH " in a) for a in choices):
            return True
    return False


def _used_packages(items: list[Item], rows: dict[str, LicenceRow]) -> list[str]:
    """Packages of the bundled DLLs and everything their rows say is compiled into them."""
    used: set[str] = set()
    todo = [item.package for item in items]
    while todo:
        package = todo.pop()
        if package in used:
            continue
        used.add(package)
        if package in rows:
            todo.extend(rows[package].static)
    return sorted(used)


def _safe_relative(name: str) -> bool:
    return bool(name) and not name.startswith("/") and "\\" not in name and ".." not in name.split("/") and ":" not in name


def _text_source(text: str, package: str, packages: dict[str, Path], licence_dir: Path) -> tuple[Path, str] | None:
    """(source file, path below licenses/<package>) for a `pkg:` or `repo:` reference, None if it is not usable."""
    kind, _, name = text.partition(":")
    if not _safe_relative(name):
        return None
    if kind == "pkg" and package in packages:
        return packages[package] / "info" / "licenses" / name, name
    if kind == "repo" and "/" not in name:
        return licence_dir / name, name
    return None


def check_licences(
    items: list[Item],
    rows: dict[str, LicenceRow],
    packages: dict[str, Path],
    licence_dir: Path,
    require_distributable: bool,
) -> list[str]:
    """All findings at once; empty means the licence gate is passed."""
    findings: list[str] = []
    for package in _used_packages(items, rows):
        row = rows.get(package)
        if row is None:
            findings.append(f"{package}: no row in the licence manifest")
            continue
        own = package in BRIDGE_PACKAGES.values()
        if not own and package not in packages:
            findings.append(f"{package}: not a package of the lock file")
            continue
        if own:
            if row.conda_licence != "-":
                findings.append(f"{package}: a bridge has no conda licence, expected '-'")
        else:
            actual = _json(packages[package] / "info" / "index.json").get("license")
            if actual != row.conda_licence:
                findings.append(f"{package}: conda licence is {actual!r}, the manifest says {row.conda_licence!r}")
        if row.spdx == "-" or licence_denied(row.spdx):
            findings.append(f"{package}: licence {row.spdx!r} must not be bundled")
        if not row.texts:
            findings.append(f"{package}: no licence text")
        for text in row.texts:
            source = _text_source(text, package, packages, licence_dir)
            if source is None:
                findings.append(f"{package}: unusable text reference {text!r}")
            elif source[0].is_symlink() or not source[0].is_file() or source[0].stat().st_size == 0:
                findings.append(f"{package}: licence text missing: {text}")
        if not own and COPYLEFT.search(row.spdx):
            if not row.sources:
                findings.append(f"{package}: copyleft licence without a source")
            recipe = packages[package] / "info" / "recipe"
            content = "".join(
                (recipe / name).read_text(encoding="utf-8", errors="replace")
                for name in ("meta.yaml", "rendered_recipe.yaml")
                if (recipe / name).is_file()
            )
            for url, digest in row.sources:
                if digest not in content:
                    findings.append(f"{package}: source sha256 {digest} of {url} is not in the build recipe")
        if require_distributable and row.redistribution != "ok":
            findings.append(f"{package}: redistribution is {row.redistribution}, not distributable")
    return findings


# --- output -----------------------------------------------------------------------------------------------------------


def _write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(text.encode("utf-8"))


def _copy(source: Path, target: Path) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)


def _copy_recipe(source: Path, target: Path) -> None:
    if not source.is_dir():
        raise BundleError(f"no build recipe: {source}")
    for path in sorted(source.rglob("*")):
        if path.is_symlink():
            raise BundleError(f"symbolic link in a build recipe: {path}")
        if path.is_file():
            _copy(path, target / path.relative_to(source))


def manifest_text(order: list[Item], sizes: dict[str, int]) -> str:
    lines = [HEADER] + [f"runtime\t{name}" for name in JAVA_RUNTIME_DLLS]
    for item in order:
        needs = ";".join(item.needs) if item.needs else "-"
        lines.append(f"library\t{item.name}\t{sizes[item.name]}\t{item.sha256}\t{item.package}\t{needs}")
    return "".join(line + "\n" for line in lines)


def _version_of(package: str, packages: dict[str, Path]) -> str:
    return str(_json(packages[package] / "info" / "index.json").get("version", "?"))


def _feedstock(package: str, packages: dict[str, Path]) -> str:
    extra = _json(packages[package] / "info" / "about.json").get("extra") or {}
    url, commit = extra.get("remote_url"), extra.get("sha")
    return f"{url} (commit {commit})" if url and commit else "not recorded in the package"


def _notices(order, used, rows, packages, version) -> str:
    out = [
        f"kSTEP {version}, native libraries for Windows x64: third-party notices",
        "=" * 70,
        "",
        "Nothing described here has been published. This is a description, not a legal opinion.",
        "",
    ]
    for package in used:
        row = rows[package]
        own = package in BRIDGE_PACKAGES.values()
        title = row.component if own else f"{row.component} {_version_of(package, packages)}"
        out += [title, f"  Package:   {package}", f"  Licence:   {row.spdx}"]
        if not own and row.conda_licence != row.spdx:
            out.append(f"  Offered as: {row.conda_licence}")
        files = [item.name for item in order if item.package == package]
        containers = sorted(p for p in used if package in rows[p].static)
        if files:
            out.append(f"  Files:     {', '.join(files)}")
        if containers:
            out.append(f"  Compiled into the files of: {', '.join(containers)}")
        for url, digest in row.sources:
            out += [f"  Source:    {url}", f"  SHA-256:   {digest}"]
        if not own:
            out.append(f"  Recipe:    {_feedstock(package, packages)}")
        out.append(f"  Texts:     {', '.join(f'{package}/{t.partition(chr(58))[2]}' for t in row.texts)}")
        if row.redistribution != "ok":
            out.append("  Redistribution: NOT CLARIFIED, do not distribute")
        if row.note != "-":
            out.append(f"  Note:      {row.note}")
        out.append("")
    return "\n".join(out)


def _source_offer(template: str, used, rows, packages, version) -> str:
    blocks = []
    for package in used:
        row = rows[package]
        if package in BRIDGE_PACKAGES.values() or not COPYLEFT.search(row.spdx):
            continue
        lines = [f"  {row.component} {_version_of(package, packages)}", f"    Licence: {row.spdx}"]
        for url, digest in row.sources:
            lines += [f"    Source:  {url}", f"    SHA-256: {digest}"]
        lines.append(f"    Build recipe: {_feedstock(package, packages)}; copy in licenses/recipes/{package}/")
        blocks.append("\n".join(lines))
    text = template.replace("@VERSION@", version).replace("@SOURCES@", "\n\n".join(blocks))
    if re.search(r"@[A-Z_]+@", text):
        raise BundleError("the source offer template has an unknown placeholder")
    return text


def write_bundle(
    out: Path,
    order: list[Item],
    rows: dict[str, LicenceRow],
    packages: dict[str, Path],
    licence_dir: Path,
    licences_text: str,
    offer_template: str,
    version: str,
) -> None:
    """Builds in `<out>.part` and renames at the end; a failure leaves nothing behind."""
    part = out.with_name(out.name + ".part")
    if out.exists() or part.exists():
        raise BundleError(f"already exists: {out if out.exists() else part}")
    part.mkdir(parents=True)
    try:
        native = part / "native"
        native.mkdir()
        sizes: dict[str, int] = {}
        for item in order:
            if not MANIFEST_DLL_NAME.fullmatch(item.name):
                raise BundleError(f"DLL name not allowed in the manifest: {item.name!r}")
            if sha256_of(item.source) != item.sha256:
                raise BundleError(f"{item.name}: changed while the bundle was built")
            target = native / item.name
            _copy(item.source, target)
            if sha256_of(target) != item.sha256:
                raise BundleError(f"{item.name}: the copy has another sha256")
            sizes[item.name] = target.stat().st_size
        _write(native / MANIFEST_NAME, manifest_text(order, sizes))

        licenses = part / "licenses"
        used = _used_packages(order, rows)
        for package in used:
            row = rows[package]
            for text in row.texts:
                source = _text_source(text, package, packages, licence_dir)
                _copy(source[0], licenses / package / source[1])
            if package not in BRIDGE_PACKAGES.values() and COPYLEFT.search(row.spdx):
                _copy_recipe(packages[package] / "info" / "recipe", licenses / "recipes" / package)
        _write(licenses / "native-licenses.tsv", "".join(line + "\n" for line in licences_text.splitlines()))
        _write(licenses / "THIRD-PARTY-NOTICES.txt", _notices(order, used, rows, packages, version))
        _write(licenses / "SOURCE-OFFER.txt", _source_offer(offer_template, used, rows, packages, version))
        part.rename(out)
    finally:
        if part.exists():
            shutil.rmtree(part, ignore_errors=True)


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(prog="bundle-windows-natives.py")
    for option in ("occt-bridge", "planegcs-bridge", "packages", "lock", "licences", "licence-dir", "offer", "out"):
        parser.add_argument(f"--{option}", type=Path, required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--require-distributable", action="store_true")
    args = parser.parse_args(argv)

    def usage(message: str) -> int:
        print(f"::error::bundle-windows-natives: {message}", file=sys.stderr)
        return 2

    for path in (args.occt_bridge, args.planegcs_bridge, args.lock, args.licences, args.offer):
        if not path.is_file():
            return usage(f"file not found: {path}")
    for path in (args.packages, args.licence_dir):
        if not path.is_dir():
            return usage(f"directory not found: {path}")
    if not VERSION.fullmatch(args.version):
        return usage("invalid version")
    out = args.out.resolve()
    if out.exists():
        return usage(f"--out already exists: {out}")
    try:
        lock = _lock_parser()(args.lock.read_text(encoding="utf-8"))
        index = index_packages(args.packages.resolve(), lock)
        dirs = package_dirs(args.packages.resolve(), lock)
        licences_text = args.licences.read_text(encoding="utf-8")
        rows = parse_licences(licences_text)
        items, _ = closure(
            {OCCT_BRIDGE: args.occt_bridge.resolve(), PLANEGCS_BRIDGE: args.planegcs_bridge.resolve()}, index
        )
        order = load_order(items)
        findings = check_licences(order, rows, dirs, args.licence_dir, args.require_distributable)
        if findings:
            for finding in findings:
                print(f"::error::bundle-windows-natives: {finding}", file=sys.stderr)
            return 1
        write_bundle(
            out, order, rows, dirs, args.licence_dir, licences_text,
            args.offer.read_text(encoding="utf-8"), args.version,
        )
    except (BundleError, OSError, ValueError) as e:
        print(f"::error::bundle-windows-natives: {e}", file=sys.stderr)
        return 1
    unresolved = [p for p in _used_packages(order, rows) if rows[p].redistribution != "ok"]
    print(f"bundled={len(order)}")
    print(f"unresolved={','.join(unresolved) or '-'}")
    if len(order) != EXPECTED_BUNDLED:
        print(f"::warning::bundle-windows-natives: {len(order)} files bundled, expected {EXPECTED_BUNDLED}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
