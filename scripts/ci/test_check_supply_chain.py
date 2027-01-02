#!/usr/bin/env python3
"""Self-test for check-supply-chain.py. Run: python3 -m unittest discover -s scripts/ci -p 'test_*.py'"""

from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location("guard", Path(__file__).with_name("check-supply-chain.py"))
guard = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(guard)

SHA = "a" * 40
RELEASE = f"""name: Release
jobs:
  attest:
    permissions:
      contents: read
      id-token: write
      attestations: write
    steps:
      - uses: actions/attest-build-provenance@{SHA} # v4.2.2
  publish:
    needs: [build, native, attest]
    permissions:
      contents: write
    steps:
      - uses: actions/checkout@{SHA} # v7.0.1
"""
DEPENDABOT = """version: 2
updates:
  - package-ecosystem: github-actions
    directory: /
  - package-ecosystem: gradle
    directory: /
  - package-ecosystem: npm
    directory: /scripts
"""
METADATA = "<verification-metadata><configuration><verify-metadata>true</verify-metadata></configuration><components>" + "".join(
    f'<component group="g" name="{p}" version="1"/>' for p in guard.PLATFORMS) + "</components></verification-metadata>"


LOCK = f"# comment\nwin-64/a-1.conda {'b' * 64}\n"


def make(root: Path, release: str = RELEASE, dependabot: str = DEPENDABOT, metadata: str | None = METADATA, ci: str = "",
         lock: str | None = LOCK) -> None:
    wf = root / ".github" / "workflows"
    wf.mkdir(parents=True)
    (wf / "release.yml").write_text(release)
    (wf / "ci.yml").write_text(ci or f"jobs:\n  b:\n    steps:\n      - uses: ./local\n      - uses: actions/checkout@{SHA} # v1\n")
    (root / ".github" / "dependabot.yml").write_text(dependabot)
    if lock is not None:
        (root / "scripts" / "ci").mkdir(parents=True)
        (root / "scripts" / "ci" / "occt-windows-x64.lock").write_text(lock)
    if metadata is not None:
        (root / "gradle").mkdir()
        (root / "gradle" / "verification-metadata.xml").write_text(metadata)


class SupplyChainGuard(unittest.TestCase):
    def findings(self, **kw: object) -> list[str]:
        with tempfile.TemporaryDirectory() as d:
            make(Path(d), **kw)  # type: ignore[arg-type]
            return guard.run(Path(d))

    def test_clean(self) -> None:
        self.assertEqual(self.findings(), [])

    def test_tag_instead_of_sha(self) -> None:
        self.assertTrue(any("not pinned" in f for f in self.findings(ci="steps:\n  - uses: actions/checkout@v4\n")))

    def test_sha_without_version_comment(self) -> None:
        self.assertTrue(any("version comment" in f for f in self.findings(ci=f"steps:\n  - uses: actions/checkout@{SHA}\n")))

    def test_dependabot_missing_ecosystem(self) -> None:
        self.assertTrue(any("no npm" in f for f in self.findings(dependabot=DEPENDABOT.replace("npm", "pip"))))

    def test_metadata_missing(self) -> None:
        self.assertTrue(any("missing" in f for f in self.findings(metadata=None)))

    def test_metadata_off(self) -> None:
        self.assertTrue(any("not true" in f for f in self.findings(metadata=METADATA.replace(">true<", ">false<"))))

    def test_metadata_platform_missing(self) -> None:
        self.assertTrue(any("windows-x64" in f for f in self.findings(metadata=METADATA.replace("windows-x64", "other"))))

    def test_lenient_in_workflow(self) -> None:
        self.assertTrue(any("verification" in f for f in self.findings(ci="run: ./gradlew check --dependency-verification lenient\n")))

    def test_comment_mention_is_fine(self) -> None:
        self.assertEqual(self.findings(ci=f"# never --dependency-verification off\nsteps:\n  - uses: actions/checkout@{SHA} # v1\n"), [])

    def test_attest_job_missing(self) -> None:
        self.assertTrue(any("'attest' missing" in f for f in self.findings(release=RELEASE.replace("  attest:", "  other:"))))

    def test_publish_does_not_need_attest(self) -> None:
        self.assertTrue(any("does not need" in f for f in self.findings(release=RELEASE.replace(", attest]", "]"))))

    def test_publish_holds_id_token(self) -> None:
        r = RELEASE.replace("      contents: write\n", "      contents: write\n      id-token: write\n")
        self.assertTrue(any("must not hold" in f for f in self.findings(release=r)))

    def test_attest_lacks_attestations(self) -> None:
        r = RELEASE.replace("      attestations: write\n", "")
        self.assertTrue(any("lacks 'attestations: write'" in f for f in self.findings(release=r)))

    def test_conda_lock_missing(self) -> None:
        self.assertTrue(any("lock missing" in f for f in self.findings(lock=None)))

    def test_conda_lock_malformed(self) -> None:
        self.assertTrue(any("line 1" in f for f in self.findings(lock="win-64/a-1.conda nohash\n")))

    def test_conda_install_without_offline(self) -> None:
        for command in (
            "run: conda create -y -p x --file y",
            "run: conda install numpy",
            'run: |\n  & "$env:CONDA\\Scripts\\conda.exe" create -y -p x',
            'run: |\n  "%CONDA%\\Scripts\\conda.exe" install x',
        ):
            with self.subTest(command=command):
                self.assertTrue(any("--offline" in f for f in self.findings(ci=command + "\n")))

    def test_conda_offline_and_comments_are_fine(self) -> None:
        ci = '# conda create is only done offline\nrun: |\n  & "x\\conda.exe" create -y --offline --file y\n  conda list\n'
        self.assertEqual(self.findings(ci=ci), [])

    def test_real_repository(self) -> None:
        root = Path(__file__).resolve().parents[2]
        self.assertEqual(guard.run(root), [])


WINDOWS_JOB = """jobs:
  build-native-windows:
    steps:
      - name: Upload reports and logs (never a DLL)
        if: failure()
        uses: actions/upload-artifact@{sha} # v7.0.2
        with:
          name: reports-windows-native
          path: |
{paths}
          retention-days: 7
"""
REPORT_PATHS = ("occt-windows/", "**/build/reports/tests/**", "**/build/test-results/**")


def windows_job(*paths: str) -> str:
    return WINDOWS_JOB.format(sha=SHA, paths="\n".join("            " + p for p in paths))


class WindowsUploads(unittest.TestCase):
    def findings(self, ci: str) -> list[str]:
        with tempfile.TemporaryDirectory() as d:
            make(Path(d), ci=ci)
            return guard.check_windows_uploads(Path(d))

    def test_reports_only(self) -> None:
        self.assertEqual(self.findings(windows_job(*REPORT_PATHS)), [])

    def test_no_such_job(self) -> None:
        self.assertEqual(self.findings(""), [])

    def test_another_path(self) -> None:
        for bad in ("C:\\occt-conda-pkgs", "${{ runner.temp }}/kstep-natives", "**/*.dll", "**/build/**"):
            self.assertTrue(any("must not upload" in f for f in self.findings(windows_job(*REPORT_PATHS, bad))), bad)

    def test_single_line_path(self) -> None:
        ci = f"jobs:\n  build-native-windows:\n    steps:\n      - uses: actions/upload-artifact@{SHA} # v7\n        with:\n          path: C:/occt-env\n"
        self.assertTrue(any("must not upload C:/occt-env" in f for f in self.findings(ci)))

    def test_second_upload_step(self) -> None:
        second = f"      - uses: actions/upload-artifact@{SHA} # v7\n        with:\n          path: occt-windows/\n"
        self.assertTrue(any("exactly one" in f for f in self.findings(windows_job(*REPORT_PATHS) + second)))

    def test_the_repository_itself(self) -> None:
        root = Path(__file__).resolve().parents[2]
        text = (root / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
        self.assertIsNotNone(guard.job_block(text, "build-native-windows"))
        self.assertEqual(guard.check_windows_uploads(root), [])


if __name__ == "__main__":
    unittest.main()
