#!/usr/bin/env python3
"""Stage the pinned prebuilt llama.cpp + ggml-hexagon runtime (sizes and SHA-256 checked)."""
import hashlib, json, sys, time, urllib.error, urllib.request
from pathlib import Path
root = Path(__file__).parent
manifest = json.loads((root / "runtime.json").read_text())
destination = Path(sys.argv[1]); destination.mkdir(parents=True, exist_ok=True)
for spec in manifest["files"]:
    target = destination / Path(spec["path"]).name
    if target.is_file() and target.stat().st_size == spec["size"] and hashlib.sha256(target.read_bytes()).hexdigest() == spec["sha256"]:
        continue
    url = "https://huggingface.co/{}/resolve/{}/{}".format(manifest["repo"], manifest["revision"], spec["path"])
    for attempt in range(4):
        try:
            with urllib.request.urlopen(url, timeout=120) as response:
                data = response.read()
            break
        except urllib.error.HTTPError as error:
            if error.code != 429 or attempt == 3:
                raise
            wait = error.headers.get("Retry-After", "")
            seconds = min(int(wait), 600) if wait.isdigit() else 60 * (attempt + 1)
            print(f"Rate limited while fetching {target.name}; retry in {seconds}s", flush=True)
            time.sleep(seconds)
    assert len(data) == spec["size"], spec["path"]
    assert hashlib.sha256(data).hexdigest() == spec["sha256"], spec["path"]
    target.write_bytes(data); print("verified", target.name)
