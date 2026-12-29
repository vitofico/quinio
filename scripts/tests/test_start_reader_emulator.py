import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "start-reader-emulator"


class StartReaderEmulatorTest(unittest.TestCase):
    def start(self, booted, emulator="exec /bin/sleep 5"):
        """Run the script with every tool replaced and only two rounds per wait."""
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tools = {
                "sudo": "exit 0",
                "avdmanager": "exit 0",
                "sleep": "exit 0",
                "seq": "printf '1\\n2\\n'",
                "adb": f"case \"$*\" in get-state) echo device;; *getprop*) echo {booted};; esac",
                "emulator/emulator": 'case "$*" in -list-avds) echo handoff;; *)'
                f' echo "the graphics driver is missing"; {emulator};; esac',
            }
            for name, body in tools.items():
                tool = root / name
                tool.parent.mkdir(exist_ok=True)
                tool.write_text(f"#!/bin/sh\n{body}\n")
                tool.chmod(0o755)
            environment = {
                "PATH": f"{root}{os.pathsep}{os.environ['PATH']}",
                "ANDROID_HOME": str(root),
                "RUNNER_TEMP": str(root),
            }
            return subprocess.run(
                ["bash", str(SCRIPT)], cwd=root, env=environment, capture_output=True, text=True
            )

    def test_an_emulator_that_never_boots_shows_its_log(self):
        completed = self.start(booted=0)
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("sys.boot_completed='0'", completed.stderr)
        self.assertIn("the graphics driver is missing", completed.stderr)

    def test_a_ready_emulator_starts_quietly(self):
        completed = self.start(booted=1)
        self.assertEqual(completed.returncode, 0, completed.stderr)
        self.assertNotIn("graphics driver", completed.stderr)


if __name__ == "__main__":
    unittest.main()
