#!/usr/bin/env python3
"""CI Scheduled execution：crawl models.dev of complete model metadata and saved to data/models.json。

Only capture and save full metadata，dont touch app builtin api.official.json。
Network or parsing failure exited with nonzero，Dont overwrite old files。
"""

import json
import os
import sys
import urllib.request

MODELS_DEV_URL = "https://models.dev/api.json"
TARGET_PATH = os.path.abspath(
    os.path.join(os.path.dirname(__file__), "..", "data", "models.json")
)
UA = "vyme-models-sync"


def fetch_remote() -> dict:
    print(f"Pull {MODELS_DEV_URL} ...")
    req = urllib.request.Request(MODELS_DEV_URL, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main() -> int:
    try:
        remote = fetch_remote()
    except Exception as e:
        print(f"Failed to pull or parse models.dev: {e}")
        return 1

    if not isinstance(remote, dict) or not remote:
        print("The remote end returns non-dictionary or empty data and gives up writing.")
        return 1

    os.makedirs(os.path.dirname(TARGET_PATH), exist_ok=True)
    with open(TARGET_PATH, "w", encoding="utf-8") as f:
        json.dump(remote, f, ensure_ascii=False, separators=(",", ":"))

    total_models = sum(
        len(v.get("models", {}))
        for v in remote.values()
        if isinstance(v, dict)
    )
    print(f"Successfully synchronized complete metadata to {TARGET_PATH}")
    print(f"contains {len(remote)} suppliers, totaling {total_models} models")
    return 0


if __name__ == "__main__":
    sys.exit(main())
