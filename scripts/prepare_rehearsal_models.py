"""Materialize the pinned full-build model packs outside the source tree."""
import hashlib
import json
import os
import shutil
import tempfile
import urllib.request
from pathlib import Path

APP = Path(__file__).resolve().parents[1] / "app"
LOCK = APP / "src/main/assets/model-lock.json"
MODEL_CACHE = APP / "offline-models/models"


def verified(path, part):
    if not path.is_file() or path.stat().st_size != part["bytes"]:
        return False
    with path.open("rb") as src:
        digest = hashlib.sha256()
        for block in iter(lambda: src.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest() == part["sha256"]


def main():
    for pack in json.loads(LOCK.read_text("utf-8"))["packs"]:
        if pack["id"] not in {"video-vlm", "language-zh", "tts"}:
            continue
        for part in pack["files"]:
            bundled = LOCK.parent / "models" / pack["id"] / part["file"]
            if bundled.is_file():
                if not verified(bundled, part):
                    raise ValueError(f"Integrity check failed for {bundled}")
                continue
            target = MODEL_CACHE / pack["id"] / part["file"]
            if verified(target, part):
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            fd, name = tempfile.mkstemp(dir=target.parent, suffix=".part")
            try:
                urls = [part["url"]] + ([part["mirror"]] if part.get("mirror") else [])
                with os.fdopen(fd, "wb") as dst:
                    for index, url in enumerate(urls):
                        try:
                            dst.seek(0)
                            dst.truncate()
                            with urllib.request.urlopen(url, timeout=120) as src:
                                shutil.copyfileobj(src, dst, 1024 * 1024)
                            dst.flush()
                            if not verified(Path(name), part):
                                raise ValueError(f"Integrity check failed for {target.name}")
                            break
                        except (OSError, ValueError):
                            if index == len(urls) - 1:
                                raise
                os.replace(name, target)
            finally:
                Path(name).unlink(missing_ok=True)


if __name__ == "__main__":
    main()
