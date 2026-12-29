"""Drive only the disposable local emulator/server lane, never a production account."""

import json
import os
import subprocess
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EVIDENCE = ROOT / "handoff-results"
ORIGIN = "http://127.0.0.1:8000"


def command(args, *, check=True):
    completed = subprocess.run(
        args, text=True, capture_output=True, timeout=60, check=False
    )
    if check and completed.returncode:
        raise RuntimeError(
            f"Handoff command failed: {args[0]}: {completed.stderr.strip()}"
        )
    return completed


def android(phase, token=None, account=None):
    args = [
        "adb",
        "shell",
        "am",
        "instrument",
        "-w",
        "-e",
        "class",
        "io.theficos.ereader.HandoffInstrumentedTest",
        "-e",
        "phase",
        phase,
    ]
    if phase == "seed":
        args += ["-e", "server", ORIGIN, "-e", "token", token, "-e", "account", account]
    args += ["io.theficos.quire.debug.test/androidx.test.runner.AndroidJUnitRunner"]
    try:
        completed = subprocess.run(
            args, text=True, capture_output=True, timeout=180, check=False
        )
        status = f"exit={completed.returncode}"
        output = completed.stdout + completed.stderr
        failed = completed.returncode != 0
    except subprocess.TimeoutExpired as exc:
        status = "timeout"
        output = ((exc.stdout or b"") + (exc.stderr or b"")).decode("utf-8", "replace")
        failed = True
    except OSError as exc:
        status = "launch error"
        output = type(exc).__name__
        failed = True
    # Do not echo adb arguments, account names or the disposable session.
    for value in (
        token,
        account,
        "handoff@example.invalid",
        os.getenv("QUINIO_HANDOFF_PASSWORD"),
    ):
        if value:
            output = output.replace(value, "[redacted]")
    (EVIDENCE / f"android-{phase}.log").write_text(f"{phase} {status}\n{output}")
    if failed or "OK (1 test)" not in output or "FAILURES" in output:
        raise RuntimeError(
            f"Android {phase} assertions failed; see retained instrumentation log"
        )


def main():
    EVIDENCE.mkdir(exist_ok=True)
    password = os.environ["QUINIO_HANDOFF_PASSWORD"]
    request = urllib.request.Request(
        ORIGIN + "/auth/v1/login",
        data=json.dumps(
            {"email": "handoff@example.invalid", "password": password}
        ).encode(),
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        session = json.load(response)
    token, account = session["token"], session["account_id"]
    if os.environ.get("GITHUB_ACTIONS"):
        print("::add-mask::" + token, flush=True)
    # Removing adb reverse actually cuts loopback transport; disabling Wi-Fi alone does not.
    command(["adb", "reverse", "--remove", "tcp:8000"], check=False)
    android("seed", token, account)
    android("offline", token, account)
    command(["adb", "reverse", "tcp:8000", "tcp:8000"])
    android("push", token, account)
    # Stop the client before the browser writes; no pooled connection can bypass
    # the disconnected transport or fetch the update behind the test driver.
    command(["adb", "reverse", "--remove", "tcp:8000"])
    command(["adb", "shell", "am", "force-stop", "io.theficos.quire.debug"])
    subprocess.run(
        ["pnpm", "exec", "playwright", "test", "-c", "playwright.handoff.config.ts"],
        cwd=ROOT / "web",
        env={**os.environ, "QUINIO_LIVE_HANDOFF": "1", "QUINIO_HANDOFF_ORIGIN": ORIGIN},
        check=True,
    )
    android("offline", token, account)
    command(["adb", "reverse", "tcp:8000", "tcp:8000"])
    android("verify", token, account)


if __name__ == "__main__":
    main()
