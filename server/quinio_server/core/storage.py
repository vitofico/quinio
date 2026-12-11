"""Durable local blob publication; errors must precede the database commit."""

import os
from pathlib import Path


def sync_path(path: Path) -> None:
    fd = os.open(path, os.O_RDONLY | os.O_CLOEXEC)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def publish(part: Path, destination: Path) -> None:
    sync_path(part)
    destination.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    # Persist creation of an account directory as well as the final filename.
    sync_path(destination.parent.parent)
    os.replace(part, destination)
    sync_path(destination.parent)
    if part.parent != destination.parent:
        sync_path(part.parent)
