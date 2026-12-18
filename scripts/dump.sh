#!/usr/bin/env bash
#
# dump.sh - dump the chat screen, UI, sidebar and input bar sources into one text file.
#
# The file is meant to be uploaded to an AI agent so it can read the real code and give
# back edits. It has three parts:
#   1. the important files, with their full paths and full contents;
#   2. binary assets, with their paths only;
#   3. other related files, with their paths only, so the agent can ask for any of them.
#
# Usage:
#   ./scripts/dump.sh                 # writes chat-ui-dump.txt in the current directory
#   ./scripts/dump.sh my-dump.txt     # writes my-dump.txt in the current directory
#
# Run it from anywhere; it always reads from the repository root.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
OUT="${1:-chat-ui-dump.txt}"
# Keep a relative output file in the directory the script was started from.
if [[ "$OUT" != /* ]]; then
  OUT="$(pwd)/$OUT"
fi

cd "$REPO_ROOT"

COMMIT="$(git rev-parse --short HEAD 2>/dev/null || echo unknown)"
BRANCH="$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo unknown)"
NOW="$(date -u '+%Y-%m-%d %H:%M UTC')"

# ---------------------------------------------------------------------------
# 1. Important files: full paths and full contents.
# ---------------------------------------------------------------------------
CORE_FILES=(
  # App shell, navigation and splash gate
  "app/src/main/java/vyme/ai/agent/MainActivity.kt"
  "app/src/main/java/vyme/ai/agent/WorkbenchPane.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/splash/VymeSplashScreen.kt"

  # Chat screen and its parts
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/AIChatPanel.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ChatHeaderComponents.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ChatInputBar.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ChatDrawer.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/MessageBubbles.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ChatMessageStyle.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/TodoDashboardBar.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ProviderDashboardBar.kt"

  # Input bar menus and sheets
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ChatPlusMenu.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ChatToolsSheet.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ChatSessionPicker.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ChatModelSheet.kt"

  # Chat state
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/AIAgentViewModel.kt"
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation/AgentUiModels.kt"

  # Mascot engine and empty state animation
  "app/src/main/java/vyme/ai/agent/core/ui/mascot/MascotFrames.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/mascot/MascotBeat.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/mascot/MascotAnimator.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/mascot/ShakeCurve.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/mascot/VymeMascot.kt"

  # Theme and shared components the chat screen uses
  "app/src/main/java/vyme/ai/agent/core/theme/AIEditorTheme.kt"
  "app/src/main/java/vyme/ai/agent/core/theme/AppFonts.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/AppTextField.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/AppSwitch.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/AdaptiveModalBottomSheet.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/SwipeToDeleteRow.kt"
  "app/src/main/java/vyme/ai/agent/core/ui/ImeInset.kt"

  # User-visible strings and window theme
  "app/src/main/res/values/strings.xml"
  "app/src/main/res/values/styles.xml"
  "app/src/main/res/values-night/styles.xml"
  "app/src/main/res/drawable/splash_background.xml"
)

# ---------------------------------------------------------------------------
# 2. Binary assets: paths only.
# ---------------------------------------------------------------------------
BINARY_PATHS=(
  "app/src/main/res/drawable-nodpi/mascot_frame_1.png"
  "app/src/main/res/drawable-nodpi/mascot_frame_2.png"
  "app/src/main/res/drawable-nodpi/mascot_frame_3.png"
  "app/src/main/res/drawable-nodpi/mascot_frame_4.png"
  "app/src/main/res/drawable-nodpi/mascot_frame_5.png"
  "app/src/main/res/drawable-nodpi/mascot_frame_6.png"
  "app/src/main/res/drawable-nodpi/mascot_frame_7.png"
  "app/src/main/res/mipmap-mdpi/ic_launcher.png"
  "app/src/main/res/mipmap-hdpi/ic_launcher.png"
  "app/src/main/res/mipmap-xhdpi/ic_launcher.png"
  "app/src/main/res/mipmap-xxhdpi/ic_launcher.png"
  "app/src/main/res/mipmap-xxxhdpi/ic_launcher.png"
  "app/src/main/res/mipmap-xxxhdpi/ic_launcher_foreground.png"
  "app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml"
  "docs/vyme-logo.png"
)

# ---------------------------------------------------------------------------
# 3. Other related files: paths only. Found on disk, then filtered.
# ---------------------------------------------------------------------------
EXTRA_FILES=(
  "app/src/main/res/values-en/strings.xml"
  "app/src/main/AndroidManifest.xml"
  "app/build.gradle.kts"
  "settings.gradle.kts"
  "CLAUDE.md"
  "README.md"
  "app/src/main/java/vyme/ai/agent/AIEditorApp.kt"
  "app/src/main/java/vyme/ai/agent/feature/workspace/presentation/WorkspaceViewModel.kt"
  "app/src/main/java/vyme/ai/agent/feature/settings/presentation/component/SettingsGroupComponents.kt"
)

EXTRA_DIRS=(
  "app/src/main/java/vyme/ai/agent/feature/agent/presentation"
  "app/src/main/java/vyme/ai/agent/feature/workspace/presentation"
  "app/src/main/java/vyme/ai/agent/feature/editor/presentation"
  "app/src/main/java/vyme/ai/agent/feature/settings/presentation/component"
  "app/src/main/java/vyme/ai/agent/core/ui"
  "app/src/main/java/vyme/ai/agent/core/theme"
)

# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------
is_core() {
  local file="$1" entry
  for entry in "${CORE_FILES[@]}"; do
    [[ "$entry" == "$file" ]] && return 0
  done
  return 1
}

section() {
  printf '\n\n\n################################################################################\n'
  printf '# %s\n' "$1"
  printf '################################################################################\n'
}

dump_content() {
  local file="$1" lines
  if [[ ! -f "$file" ]]; then
    printf '\n===== FILE (missing): %s =====\n' "$file"
    return
  fi
  lines="$(wc -l < "$file" | tr -d ' ')"
  printf '\n\n===== FILE: %s (%s lines) =====\n\n' "$file" "$lines"
  cat "$file"
  printf '\n'
}

dump_path_only() {
  local file="$1"
  if [[ ! -f "$file" ]]; then
    printf '%s  (missing)\n' "$file"
    return
  fi
  local lines
  if grep -Iq . "$file" 2>/dev/null; then
    lines="$(wc -l < "$file" | tr -d ' ')"
    printf '%s  (%s lines)\n' "$file" "$lines"
  else
    local size
    size="$(wc -c < "$file" | tr -d ' ')"
    printf '%s  (binary, %s bytes)\n' "$file" "$size"
  fi
}

# ---------------------------------------------------------------------------
# Build the extension list: find files, skip core files and duplicates.
# ---------------------------------------------------------------------------
SEEN=$'\n'
mark_seen() { SEEN+="$1"$'\n'; }
is_seen() { [[ "$SEEN" == *$'\n'"$1"$'\n'* ]]; }

for entry in "${CORE_FILES[@]}" "${BINARY_PATHS[@]}" "${EXTRA_FILES[@]}"; do
  mark_seen "$entry"
done

DISCOVERED=()
while IFS= read -r file; do
  rel="${file#"$REPO_ROOT"/}"
  is_seen "$rel" && continue
  mark_seen "$rel"
  DISCOVERED+=("$rel")
done < <(
  find "${EXTRA_DIRS[@]}" -type f \( -name '*.kt' -o -name '*.xml' \) 2>/dev/null | sort
)

# ---------------------------------------------------------------------------
# Write the dump
# ---------------------------------------------------------------------------
{
  printf '# VymeAgent - chat screen UI source dump\n\n'
  printf -- '- Repository: VymeAgent (Android, Kotlin + Jetpack Compose)\n'
  printf -- '- Branch: %s, commit: %s\n' "$BRANCH" "$COMMIT"
  printf -- '- Generated: %s\n' "$NOW"
  printf -- '- All paths are relative to the repository root.\n'
  printf '\n'
  printf '## How to read this dump\n\n'
  printf '1. Part 1 holds the files that matter for the chat screen, sidebar, input bar and UI: full path and full content.\n'
  printf '2. Part 2 lists binary assets by path only (images, launcher icons) because their bytes are not useful in text.\n'
  printf '3. Part 3 lists other related files by path only. Ask for any path there and the full content can be sent next.\n'
  printf '\n'
  printf 'UI text lives in `res/values/strings.xml`. Use `stringResource(R.string.xxx)`; do not hardcode user-visible text.\n'
  printf 'Follow Conventional Commits: `<type>(<scope>): <subject>`.\n'

  section "INDEX OF PART 1 FILES"
  for entry in "${CORE_FILES[@]}"; do
    dump_path_only "$entry"
  done

  section "PART 1 - IMPORTANT FILES (FULL CONTENT)"
  for entry in "${CORE_FILES[@]}"; do
    dump_content "$entry"
  done

  section "PART 2 - BINARY ASSETS (PATHS ONLY)"
  printf 'These files are images or drawables. Their content is not text, so only the path is listed.\n\n'
  for entry in "${BINARY_PATHS[@]}"; do
    dump_path_only "$entry"
  done

  section "PART 3 - MORE RELATED FILES (PATHS ONLY)"
  printf 'Files that often matter for chat-screen edits: the rest of the chat components, other screens,\n'
  printf 'settings, workspace and project code. Ask for the full content of any path below.\n\n'
  printf -- '-- Named extras --\n'
  for entry in "${EXTRA_FILES[@]}"; do
    dump_path_only "$entry"
  done
  printf '\n-- Found under the chat, workspace, editor, settings and core packages --\n'
  for entry in "${DISCOVERED[@]}"; do
    dump_path_only "$entry"
  done
} > "$OUT"

SIZE="$(du -h "$OUT" | cut -f1)"
LINES="$(wc -l < "$OUT" | tr -d ' ')"
printf 'Wrote %s (%s lines, %s)\n' "$OUT" "$LINES" "$SIZE"
printf 'Part 1 files: %s, part 2 paths: %s, part 3 paths: %s\n' \
  "${#CORE_FILES[@]}" "${#BINARY_PATHS[@]}" "$(( ${#EXTRA_FILES[@]} + ${#DISCOVERED[@]} ))"
