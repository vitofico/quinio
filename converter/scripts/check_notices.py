"""Check the license inventory as the deployed conversion worker."""

import re
import sys
from pathlib import Path


def check(root: Path):
    inventory = (root / "INDEX").read_text()
    for tool, name in (
        ("quire-convert", "quire-convert-LICENSE"),
        ("Calibre", "calibre-LICENSE"),
        ("EPUBCheck", "epubcheck-LICENSE"),
    ):
        if not re.search(rf"^{tool} [0-9][^ ]* {name}( |$)", inventory, re.MULTILINE):
            raise SystemExit(f"{tool} missing from INDEX or has no version")
        paths = [root / name]
        if tool == "EPUBCheck":
            paths.extend(
                root / "epubcheck-dependencies" / f"{license_name}.txt"
                for license_name in ("Apache-2.0", "BSD-3-Clause", "MIT", "MPL-2.0", "W3C")
            )
        for path in paths:
            if not path.is_file() or not path.read_bytes().strip():
                raise SystemExit(f"{tool} missing notice {path}")


if __name__ == "__main__":
    check(Path(sys.argv[1]))
