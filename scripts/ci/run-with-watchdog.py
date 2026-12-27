#!/usr/bin/env python3
"""Run a build command and keep evidence when it stalls or takes too long (Windows probe, ADR-0217).

Usage: run-with-watchdog.py --progress <log> --dumps <dir> --limit-minutes N --stall-minutes M [--max-dumps 5]
       -- <command...>

* The progress log (test-progress.init.gradle.kts) not changing for M minutes writes a thread dump of the Java
  processes of this build; the next one comes after another M minutes, at most --max-dumps stall dumps.
* After N minutes: one more dump, then only the Gradle test workers of this build are killed; if the command has not
  ended 120 seconds later, its process tree is killed. Exit code 124.
* Otherwise the exit code of the command is passed through.

"Of this build" means: descendants of the started command or of a Gradle daemon named in the progress log (the daemon
is not a child of gradlew). Environment variables and JVM arguments are never written. Standard library only.
"""

from __future__ import annotations

import argparse
import os
import shutil
import signal
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Callable

EXIT_LIMIT = 124
WORKER_MAIN = "GradleWorkerMain"
TOOL_TIMEOUT_SECONDS = 60
GRACE_SECONDS = 120


def java_tool(name: str) -> str:
    home = os.environ.get("JAVA_HOME")
    if home:
        candidate = Path(home) / "bin" / (name + (".exe" if os.name == "nt" else ""))
        if candidate.is_file():
            return str(candidate)
    return shutil.which(name) or name


def tool_output(command: list[str]) -> str:
    result = subprocess.run(
        command,
        capture_output=True,
        timeout=TOOL_TIMEOUT_SECONDS,
        check=False,
        encoding="utf-8",
        errors="replace",
    )
    return result.stdout + result.stderr


def parent_map() -> dict[int, int]:
    """pid -> parent pid of all processes; empty when it cannot be determined."""
    if os.name == "nt":
        command = [
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            'Get-CimInstance Win32_Process | ForEach-Object { "$($_.ProcessId) $($_.ParentProcessId)" }',
        ]
    else:
        command = ["ps", "-A", "-o", "pid=,ppid="]
    try:
        text = tool_output(command)
    except (OSError, subprocess.SubprocessError):
        return {}
    parents: dict[int, int] = {}
    for line in text.splitlines():
        parts = line.split()
        if len(parts) == 2 and all(p.isdigit() for p in parts):
            parents[int(parts[0])] = int(parts[1])
    return parents


def belongs_to(pid: int, roots: set[int], parents: dict[int, int]) -> bool:
    seen: set[int] = set()
    while pid > 0 and pid not in seen:
        if pid in roots:
            return True
        seen.add(pid)
        pid = parents.get(pid, 0)
    return False


def daemon_pids(progress: Path) -> set[int]:
    try:
        text = progress.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return set()
    pids: set[int] = set()
    for line in text.splitlines():
        fields = line.split("\t")
        if len(fields) == 3 and fields[1] == "DAEMON" and fields[2].isdigit():
            pids.add(int(fields[2]))
    return pids


def java_processes() -> list[tuple[int, str]]:
    """(pid, main class) of the running JVMs, from `jps -l` (no arguments, no JVM options)."""
    processes: list[tuple[int, str]] = []
    for line in tool_output([java_tool("jps"), "-l"]).splitlines():
        parts = line.split(maxsplit=1)
        if parts and parts[0].isdigit():
            main_class = parts[1].strip() if len(parts) > 1 else ""
            if not main_class.endswith(("jps", "Jps", "jcmd", "JCmd")):
                processes.append((int(parts[0]), main_class))
    return processes


def write_dump(target: Path, roots: set[int]) -> None:
    """Thread dumps of the JVMs of this build; of all JVMs when the process tree cannot be determined."""
    target.parent.mkdir(parents=True, exist_ok=True)
    with target.open("w", encoding="utf-8") as out:
        try:
            processes = java_processes()
        except (OSError, subprocess.SubprocessError) as error:
            out.write(f"jps failed: {error}\n")
            return
        parents = parent_map()
        if not parents:
            out.write("process tree unknown: dumping every JVM\n")
        for pid, main_class in processes:
            if parents and not belongs_to(pid, roots, parents):
                continue
            out.write(f"===== {pid} {main_class} =====\n")
            try:
                out.write(tool_output([java_tool("jcmd"), str(pid), "Thread.print", "-l"]))
            except (OSError, subprocess.SubprocessError) as error:
                out.write(f"jcmd failed: {error}\n")
            out.write("\n")
            out.flush()


def kill_test_workers(roots: set[int]) -> None:
    """Kills the Gradle worker JVMs of this build only; does nothing when that cannot be established."""
    try:
        processes = java_processes()
    except (OSError, subprocess.SubprocessError) as error:
        print(f"watchdog: jps failed: {error}", flush=True)
        return
    parents = parent_map()
    for pid, main_class in processes:
        if WORKER_MAIN in main_class and belongs_to(pid, roots, parents):
            print(f"watchdog: killing test worker {pid}", flush=True)
            try:
                os.kill(pid, getattr(signal, "SIGKILL", signal.SIGTERM))
            except OSError as error:
                print(f"watchdog: could not kill {pid}: {error}", flush=True)


def kill_tree(process: subprocess.Popen) -> None:
    if os.name == "nt":
        subprocess.run(["taskkill", "/T", "/F", "/PID", str(process.pid)], check=False, capture_output=True)
    else:
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass


def mark_limit(progress: Path) -> None:
    """Appends a LIMIT line: Gradle reports the running case as SKIPPED once its worker is killed, so the summary takes
    the open cases from this point of the log."""
    try:
        with progress.open("a", encoding="utf-8", newline="\n") as log:
            log.write(f"{datetime.now(timezone.utc).isoformat()}\tLIMIT\n")
    except OSError as error:
        print(f"watchdog: could not mark the progress log: {error}", flush=True)


def signature(path: Path) -> tuple[int, int] | None:
    try:
        stat = path.stat()
    except OSError:
        return None
    return (stat.st_size, stat.st_mtime_ns)


def run(
    command: list[str],
    progress: Path,
    dumps: Path,
    limit_seconds: float,
    stall_seconds: float,
    max_dumps: int = 5,
    dump: Callable[[Path, set[int]], None] = write_dump,
    kill_workers: Callable[[set[int]], None] = kill_test_workers,
    poll_seconds: float = 5.0,
    grace_seconds: float = GRACE_SECONDS,
) -> int:
    process = subprocess.Popen(command, start_new_session=os.name != "nt")
    started = changed = last_dump = time.monotonic()
    seen = signature(progress)
    stall_dumps = 0

    def safe_dump(name: str) -> None:
        print(f"watchdog: writing {name}", flush=True)
        try:
            dump(dumps / name, {process.pid} | daemon_pids(progress))
        except Exception as error:  # diagnosis must never end the run
            print(f"watchdog: dump failed: {error}", flush=True)

    try:
        while True:
            try:
                code = process.wait(timeout=poll_seconds)
                return code if code >= 0 else 128 - code
            except subprocess.TimeoutExpired:
                pass
            now = time.monotonic()
            current = signature(progress)
            if current != seen:
                seen, changed = current, now
            if now - started >= limit_seconds:
                print("watchdog: time limit reached", flush=True)
                mark_limit(progress)
                safe_dump("limit.txt")
                kill_workers({process.pid} | daemon_pids(progress))
                try:
                    process.wait(timeout=grace_seconds)
                except subprocess.TimeoutExpired:
                    print("watchdog: killing the process tree", flush=True)
                    kill_tree(process)
                    process.wait()
                return EXIT_LIMIT
            if stall_dumps < max_dumps and now - changed >= stall_seconds and now - last_dump >= stall_seconds:
                stall_dumps += 1
                last_dump = now
                safe_dump(f"stall-{stall_dumps}.txt")
    finally:
        if process.poll() is None:
            kill_tree(process)


def main(argv: list[str]) -> int:
    if "--" not in argv:
        print("usage: run-with-watchdog.py [options] -- <command...>", file=sys.stderr)
        return 2
    split = argv.index("--")
    parser = argparse.ArgumentParser(prog="run-with-watchdog.py")
    parser.add_argument("--progress", type=Path, required=True)
    parser.add_argument("--dumps", type=Path, required=True)
    parser.add_argument("--limit-minutes", type=float, required=True)
    parser.add_argument("--stall-minutes", type=float, required=True)
    parser.add_argument("--max-dumps", type=int, default=5)
    args = parser.parse_args(argv[1:split])
    command = argv[split + 1 :]
    if not command:
        parser.error("no command after --")
    return run(
        command,
        args.progress,
        args.dumps,
        args.limit_minutes * 60,
        args.stall_minutes * 60,
        args.max_dumps,
    )


if __name__ == "__main__":
    sys.exit(main(sys.argv))
