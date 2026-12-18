#!/usr/bin/env python3
"""Manually execute before publishing：Update builtin models.dev Model metadata snapshot（app/src/main/assets/api.official.json）。

api.official.json structure：
- Keep only the existing builtin snapshots provider，Do not introduce new provider；These provider New models under can be added directly。
- each provider node division models outside，also written name / type / baseUrl Field，for「Add from preset library」Panel display and prefilling。
- Print an error and exit with nonzero when network pull or parse fails，Never modify existing files。
usage：python3 scripts/update-models-dev-assets.py
"""

import json
import os
import sys
import urllib.request

MODELS_DEV_URL = "https://models.dev/api.json"
ASSET_PATH = os.path.abspath(
    os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "api.official.json")
)
UA = "vyme-assets-updater"

# The default Base URL of the official provider (fallback when the api field of models.dev is missing).
DEFAULT_BASE_URL = {
    "openai": "https://api.openai.com/",
    "anthropic": "https://api.anthropic.com/",
    "google": "https://generativelanguage.googleapis.com/",
}

# Per-provider override: The api/npm fields of models.dev sometimes don't match the protocols/endpoints the App expects,
# This is forced to overwrite when generating the preset (baseUrl is adopted directly without going through the /v1 clipping of normalize_base_url).
#   - xai: models.dev api defaults to the openai official address, which should actually be the xAI official endpoint.
#   - minimax/minimax-cn series: npm is anthropic is just a compatible variant provided by MiniMax,
#     By default, the OpenAI compatible endpoint is still used for access (the App will spell /v1/chat/completions).
PROVIDER_OVERRIDES = {
    "xai": {"baseUrl": "https://api.x.ai/"},
    "minimax": {"type": "OPENAI", "baseUrl": "https://api.minimax.io/"},
    "minimax-cn": {"type": "OPENAI", "baseUrl": "https://api.minimaxi.com/"},
    "minimax-coding-plan": {"type": "OPENAI", "baseUrl": "https://api.minimax.io/"},
    "minimax-cn-coding-plan": {"type": "OPENAI", "baseUrl": "https://api.minimaxi.com/"},
}


def trim_model(mv: dict) -> dict:
    out = {}
    for key in ("id", "name", "tool_call", "temperature", "reasoning", "reasoning_options", "limit"):
        if key in mv:
            out[key] = mv[key]
    modalities = mv.get("modalities", {})
    if isinstance(modalities, dict) and "input" in modalities:
        out["modalities"] = {"input": modalities["input"]}
    if "cost" in mv:
        out["cost"] = mv["cost"]
    return out


def map_type(npm: str) -> str:
    """Protocol types (OPENAI/ANTHROPIC/GEMINI) mapped by npm fields in models.dev."""
    if not npm:
        return "OPENAI"
    n = npm.lower()
    if "anthropic" in n:
        return "ANTHROPIC"
    if "google" in n:
        return "GEMINI"
    return "OPENAI"


def normalize_base_url(raw: str, pid: str) -> str:
    """neat Base URL：remove trailing slash；OPENAI If the compatible path is /v1 then remove，
    because App Will splice itself v1/chat/completions，avoid /v1/v1/...。"""
    if not raw:
        return DEFAULT_BASE_URL.get(pid, "https://api.openai.com/")
    url = raw.strip().rstrip("/")
    if url.endswith("/v1"):
        url = url[: -len("/v1")].rstrip("/")
    return url


def build_provider_meta(pid: str, pv: dict) -> dict:
    """Calculate the display metadata (name / type / baseUrl) of a single provider and write it to the provider node of api.official.json."""
    npm = pv.get("npm")
    override = PROVIDER_OVERRIDES.get(pid, {})
    base_url = override.get("baseUrl") if "baseUrl" in override else normalize_base_url(pv.get("api"), pid)
    return {
        "name": pv.get("name") or pid,
        "type": override.get("type", map_type(npm)),
        "baseUrl": base_url,
    }


def fetch_remote() -> dict:
    print(f"Pull {MODELS_DEV_URL} ...")
    req = urllib.request.Request(MODELS_DEV_URL, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main() -> int:
    if not os.path.isfile(ASSET_PATH):
        print(f"Error: Built-in snapshot {ASSET_PATH} not found")
        return 1

    with open(ASSET_PATH, encoding="utf-8") as f:
        current = json.load(f)
    providers = list(current.keys())

    try:
        remote = fetch_remote()
    except Exception as e:
        print(f"Failed to pull/parse ({e}), skip update, keep existing files")
        return 1

    if not isinstance(remote, dict):
        print("The remote data format is abnormal, skip the update and keep the existing files.")
        return 1

    # 1) Update api.official.json (only keep existing providers, merge new models, and write provider display metadata)
    merged = {}
    for pid in providers:
        net_models = remote.get(pid, {}).get("models", {})
        models = {
            mid: trim_model(mv)
            for mid, mv in net_models.items()
            if isinstance(mv, dict)
        }
        for mid, mv in current.get(pid, {}).get("models", {}).items():
            if mid not in models:
                models[mid] = mv
        remote_pv = remote.get(pid, {})
        meta = build_provider_meta(pid, remote_pv) if isinstance(remote_pv, dict) else {}
        merged[pid] = {**meta, "models": models}

    old_total = sum(len(p.get("models", {})) for p in current.values())
    new_total = sum(len(p.get("models", {})) for p in merged.values())
    if new_total == 0:
        print("The merge result is empty and the update is abandoned.")
        return 1

    with open(ASSET_PATH, "w", encoding="utf-8") as f:
        json.dump(merged, f, ensure_ascii=False, separators=(",", ":"))
    print(f"Updated {ASSET_PATH}")
    for pid in providers:
        old = len(current.get(pid, {}).get("models", {}))
        new = len(merged.get(pid, {}).get("models", {}))
        flag = "(New model)" if new > old else ""
        print(f"  {pid}: {old} -> {new} {flag}")
    print(f"Total: {old_total} -> {new_total} models")
    return 0


if __name__ == "__main__":
    sys.exit(main())
