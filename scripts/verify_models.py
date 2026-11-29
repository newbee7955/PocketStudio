"""Verify the model payloads shipped with the offline Android build."""
import hashlib
import json
from pathlib import Path


def main():
    assets = Path(__file__).resolve().parents[1] / "app" / "src" / "main" / "assets"
    manifest = json.loads((assets / "model-lock.json").read_text(encoding="utf-8"))
    checked = 0
    total = 0
    for pack in manifest["packs"]:
        if not pack["bundled"]:
            continue
        for part in pack["files"]:
            path = assets / "models" / pack["id"] / part["file"]
            if not path.is_file() and pack["id"] in {"video-vlm", "language-zh", "tts"}:
                path = assets.parents[2] / "offline-models" / "models" / pack["id"] / part["file"]
            digest = hashlib.sha256()
            with path.open("rb") as stream:
                for block in iter(lambda: stream.read(1024 * 1024), b""):
                    digest.update(block)
            if path.stat().st_size != part["bytes"] or digest.hexdigest() != part["sha256"]:
                raise SystemExit(f"Model verification failed: {path}")
            checked += 1
            total += part["bytes"]
    print(f"Verified {checked} model files, {total:,} bytes")


if __name__ == "__main__":
    main()
