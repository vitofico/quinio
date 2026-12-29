"""Black-box smoke tests for the disposable API 35 English emulator.

Use actual accessibility labels and nonempty screen bounds. Readium can expose
other pages in the accessibility tree, but their nodes have empty bounds.
"""

import argparse
import os
import re
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET
from pathlib import Path

TITLE = "Readium selection laboratory"
FIRST = "This original synthetic book exists only to test selection and highlighting."
SECOND = (
    "A second resource has its own target: the patient reader finds the green compass."
)


def adb(*args, data=None):
    call = subprocess.run(
        ["adb", *map(str, args)],
        input=data,
        capture_output=True,
        timeout=60,
        check=True,
    )
    return call.stdout


def shell(*args):
    return adb("shell", *args).decode()


def visible():
    raw = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    if b"</hierarchy>" not in raw:
        return []
    tree = ET.fromstring(raw.split(b"</hierarchy>")[0] + b"</hierarchy>")
    nodes = []
    for node in tree.iter("node"):
        left, top, right, bottom = map(
            int, re.findall(r"-?\d+", node.get("bounds", ""))
        )
        if left >= right or top >= bottom or node.get("enabled") == "false":
            continue
        label = node.get("text") or node.get("content-desc") or ""
        if node.get("class") == "android.widget.EditText":
            label = "editable-comment"
        nodes.append((label, ((left + right) // 2, (top + bottom) // 2)))
    return nodes


def wait(label, *, chrome=False):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        nodes = visible()
        print(f"Looking for {label} ({len(nodes)} visible controls)", flush=True)
        for text, center in nodes:
            if text == "Got it" or (label == SECOND and text == "Keep synced position"):
                shell("input", "tap", *center)
                break
        else:
            for text, center in nodes:
                if text == label or (label == "Import book" and text == "Import EPUB") or (label == TITLE and text.startswith(TITLE)):
                    return center
            if chrome and nodes:
                shell("input", "tap", 360, 720)
        time.sleep(0.7)
    raise RuntimeError(f"Expected visible {label!r}")


def tap(label, **options):
    shell("input", "tap", *wait(label, **options))


def launch(package):
    shell("am", "force-stop", package)
    shell("am", "start", "-W", "-n", package + "/io.theficos.ereader.MainActivity")


def import_book(package):
    name = f"Readium-{uuid.uuid4().hex}.epub"
    media = "content://media/external/file"
    shell(
        "content",
        "insert",
        "--uri",
        media,
        "--bind",
        "_display_name:s:" + name,
        "--bind",
        "mime_type:s:application/epub+zip",
        "--bind",
        "relative_path:s:Download",
    )
    listing = shell(
        "content", "query", "--uri", media, "--projection", "_id:_display_name"
    )
    row = next(line for line in listing.splitlines() if name in line)
    uri = media + "/" + re.search(r"_id=(\d+)", row)[1]
    fixture = Path("reader/src/test/resources/highlights/selection.epub")
    adb("shell", "content", "write", "--uri", uri, data=fixture.read_bytes())
    shell(
        "am",
        "start",
        "-W",
        "--grant-read-uri-permission",
        "-n",
        package + "/io.theficos.ereader.sideload.ImportActivity",
        "-a",
        "android.intent.action.VIEW",
        "-d",
        uri,
        "-t",
        "application/epub+zip",
    )
    wait(TITLE)


def open_highlight_picker():
    # Android draws the floating toolbar outside the app accessibility tree.
    # Wait for the popup to settle above the selected word before tapping the
    # first (Highlight) action. A WebView re-layout can cancel the first press.
    for attempt in range(3):
        time.sleep(1.0)
        shell("input", "swipe", 128, 408, 128, 408, 950)
        deadline = time.monotonic() + 25
        last = None
        while time.monotonic() < deadline:
            time.sleep(0.7)
            windows = shell("dumpsys", "window", "windows")
            popup = next(
                (
                    w
                    for w in re.split(r"Window #\d+ Window", windows)
                    if "PopupWindow:" in w and "mViewVisibility=0x0" in w
                ),
                "",
            )
            # With an overflow menu the window is taller than the bar it shows, so
            # go by the area that takes touches.
            frame = re.search(
                r"touchable region=SkRegion\(\((\d+),(\d+),(\d+),(\d+)\)\)", popup
            )
            if frame:
                left, top, right, bottom = map(int, frame.groups())
                if (
                    right - left > 200
                    and 0 < bottom - top < 200
                    and last == frame.groups()
                ):
                    print(
                        f"Highlight action attempt {attempt + 1}, toolbar {last}",
                        flush=True,
                    )
                    shell("input", "tap", left + 100, (top + bottom) // 2)
                    break
                last = frame.groups()
        # Verify the app received the actual action, never call a repository here.
        for _ in range(3):
            time.sleep(1)
            labels = [text for text, _ in visible()]
            if "Highlight passage" in labels:
                return
            if "Done" not in labels and labels:
                break
    raise RuntimeError(
        "The Android selection toolbar did not open the highlight picker"
    )


def run(phase):
    if (
        os.getenv("QUINIO_TEST_AVD") != "disposable"
        or shell("getprop", "ro.kernel.qemu").strip() != "1"
    ):
        raise RuntimeError("Only run this smoke test on a disposable emulator")
    package = "io.theficos.quire" + ("" if phase == "offline" else ".debug")
    if phase == "highlight":
        # The handoff has finished. Discard only its disposable, synthetic account.
        assert "Success" in shell("pm", "clear", package)
    if phase in ("offline", "highlight"):
        shell("svc", "wifi", "disable")
        shell("svc", "data", "disable")
        launch(package)
        tap("Read on this device")
        wait("Import book")
        import_book(package)
    launch(package)
    tap(TITLE)
    if phase == "offline":
        wait(FIRST)
        launch(package)
        tap(TITLE)
        wait(FIRST)
    elif phase == "handoff":
        wait(SECOND)
        tap("More", chrome=True)
        tap("Highlights")
        tap("Web return — café 字")
        wait(FIRST)
    elif phase == "highlight":
        wait(FIRST)
        tap("Highlight", chrome=True)
        wait("Done")
        open_highlight_picker()
        tap("editable-comment")
        time.sleep(0.8)
        shell("input", "text", "OfflinePickerNote")
        time.sleep(1)
        tap("Save")
        wait("Done")
        launch(package)
        tap(TITLE)
        wait(FIRST)
        tap("More", chrome=True)
        tap("Highlights")
        wait("OfflinePickerNote")
        assert sum(label == "OfflinePickerNote" for label, _ in visible()) == 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=["offline", "handoff", "highlight"])
    args = parser.parse_args()
    run(args.phase)
    print(f"Android {args.phase} UI verified")
