import importlib.util
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location(
    "handoff", SCRIPTS / "run-live-handoff.py"
)
handoff = importlib.util.module_from_spec(spec)
spec.loader.exec_module(handoff)


class DeliveryTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.scripts = self.root / "scripts"
        self.scripts.mkdir()
        self.env = {**os.environ, "PATH": f"{self.root}:{os.environ['PATH']}"}

    def script(self, name, body):
        path = self.root / name
        path.write_text("#!/bin/bash\nset -eu\n" + body)
        path.chmod(0o755)

    def test_build_image_tracks_dockerfile_and_preserves_caches(self):
        for name in ("dgradle", "android-image"):
            shutil.copyfile(SCRIPTS / name, self.scripts / name)
        self.script(
            "docker",
            """
echo "$*" >> calls
case $1 in
  image) test -f "$3" ;;
  build) while [[ "$1" != -t ]]; do shift; done; touch "$2" ;;
esac
""",
        )
        for content in ("A", "A", "B", "A"):
            (self.root / "Dockerfile").write_text(content)
            subprocess.run(
                ["bash", "scripts/dgradle", ":app:testDebugUnitTest", "--stacktrace"],
                env=self.env,
                cwd=self.root,
                check=True,
            )
        calls = (self.root / "calls").read_text().splitlines()
        self.assertEqual(len([s for s in calls if s.startswith("build ")]), 2)
        runs = [s for s in calls if s.startswith("run ")]
        self.assertEqual(len(runs), 4)
        self.assertEqual(runs[0], runs[3])
        self.assertNotEqual(runs[0], runs[2])
        for arg in (
            "quire-gradle-cache:",
            "quire-android-cache:",
            "quire-m2-cache:",
            "./gradlew :app:testDebugUnitTest --stacktrace",
        ):
            self.assertIn(arg, runs[0])

    def test_note_staged_once_under_computed_code(self):
        shutil.copyfile(SCRIPTS / "ci-version", self.scripts / "ci-version")
        self.script("git", """if [[ "$1" == mv ]]; then mv "$2" "$3"; fi""")
        (self.scripts / "android-release.py").write_text(
            'import sys\nif "--next-version-code" in sys.argv: print(261212123)\n'
        )
        props = self.root / "gradle.properties"
        props.write_text("VERSION_NAME=old\nVERSION_CODE=123\n")
        notes = self.root / "fastlane/metadata/android/en-US"
        (notes / "changelogs").mkdir(parents=True)
        (notes / "pending.txt").write_text("New note")
        for _ in range(2):
            subprocess.run(
                ["bash", "scripts/ci-version", "2026-12-12T12:00:00Z"],
                cwd=self.root,
                env={
                    **self.env,
                    "GITHUB_REF": "refs/heads/main",
                    "GITHUB_RUN_NUMBER": "101",
                },
                check=True,
            )
            self.assertEqual(
                (notes / "changelogs/261212123.txt").read_text(), "New note"
            )
            self.assertFalse((notes / "pending.txt").exists())

    def test_failed_phase_keeps_safe_diagnostics(self):
        for failure, expected in ((None, "exit=1"), (True, "timeout")):
            with (
                patch.object(handoff, "EVIDENCE", self.root),
                patch.object(subprocess, "run") as run,
            ):
                if failure:
                    run.side_effect = subprocess.TimeoutExpired(
                        ["adb"], 10, output=b"partial red-token"
                    )
                else:
                    run.return_value = subprocess.CompletedProcess(
                        ["adb"], 1, "partial red-token", "user@example.invalid"
                    )
                with self.assertRaisesRegex(RuntimeError, "seed"):
                    handoff.android("seed", "red-token", "user@example.invalid")
                log = (self.root / "android-seed.log").read_text()
                self.assertIn(expected, log)
                self.assertIn("partial", log)
                self.assertNotIn("red-token", log)
                self.assertNotIn("user@example.invalid", log)
