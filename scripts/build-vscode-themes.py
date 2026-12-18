#!/usr/bin/env python3
"""merge VSCode default theme（Dark+/Light+）for tm4e Single file that can be loaded directly JSON。

VSCode The topic is JSONC（Includes comments and trailing commas）And use "include" Inherit base theme，
tm4e of IThemeSource Not parsed include、Comments are also not tolerated。This is merged offline during the build phase：
Basic themes(dark_vs/light_vs)of colors + tokenColors base，Parent topic(dark_plus/light_plus)
of tokenColors Append after（same scope The latter covers），semanticTokenColors merge coverage，
Produce pure JSON put in app/src/main/assets/textmate/{dark_plus,light_plus}.json。

Release/If you need to refresh the color when upgrading dependencies，Just rerun this script。
"""
import json
import re
import urllib.request
from pathlib import Path

BASE = "https://raw.githubusercontent.com/microsoft/vscode/1.85.0/extensions/theme-defaults/themes/"
OUT_DIR = Path(__file__).resolve().parent.parent / "app/src/main/assets/textmate"

PAIRS = [
    ("dark_vs.json", "dark_plus.json", "dark_plus.json", "dark"),
    ("light_vs.json", "light_plus.json", "light_plus.json", "light"),
]


def strip_jsonc(text: str) -> str:
    # Scan character by character, stripping only // line comments and /* * / block comments outside the string to avoid accidental damage.
    # // in a string like "vscode://schemas/...". Finally remove the trailing comma.
    out = []
    i, n = 0, len(text)
    in_str = False
    while i < n:
        c = text[i]
        if in_str:
            out.append(c)
            if c == "\\" and i + 1 < n:
                out.append(text[i + 1])
                i += 2
                continue
            if c == '"':
                in_str = False
            i += 1
            continue
        if c == '"':
            in_str = True
            out.append(c)
            i += 1
            continue
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            i += 2
            while i < n and text[i] not in "\n\r":
                i += 1
            continue
        if c == "/" and i + 1 < n and text[i + 1] == "*":
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                i += 1
            i += 2
            continue
        out.append(c)
        i += 1
    cleaned = "".join(out)
    # Remove trailing commas in objects/arrays
    cleaned = re.sub(r",(\s*[}\]])", r"\1", cleaned)
    return cleaned


def load(name: str) -> dict:
    raw = urllib.request.urlopen(BASE + name, timeout=30).read().decode("utf-8")
    return json.loads(strip_jsonc(raw), strict=False)


def merge(base_name: str, plus_name: str, out_name: str, kind: str) -> None:
    base = load(base_name)
    plus = load(plus_name)

    merged = {
        "name": plus.get("name", base.get("name")),
        "type": kind,
        "colors": base.get("colors", {}),
        "tokenColors": base.get("tokenColors", []) + plus.get("tokenColors", []),
        "semanticHighlighting": True,
        "semanticTokenColors": {
            **base.get("semanticTokenColors", {}),
            **plus.get("semanticTokenColors", {}),
        },
    }

    # sora's TextMateColorScheme reads old key editorIndentGuide.background(/activeBackground) mapping
    # Indent guide color; VSCode 1.85 uses a new key with a 1 suffix, and adds the old key for color picking.
    colors = merged["colors"]
    if "editorIndentGuide.background1" in colors:
        colors.setdefault("editorIndentGuide.background", colors["editorIndentGuide.background1"])
    if "editorIndentGuide.activeBackground1" in colors:
        colors.setdefault("editorIndentGuide.activeBackground", colors["editorIndentGuide.activeBackground1"])

    out = OUT_DIR / out_name
    out.write_text(json.dumps(merged, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"{out_name}: {len(merged['tokenColors'])} token rules, {len(merged['colors'])} colors")


if __name__ == "__main__":
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    for args in PAIRS:
        merge(*args)
