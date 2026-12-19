#!/usr/bin/env bash
# Sends build files to a Telegram group topic.
#
# Usage: scripts/notify-telegram.sh "<caption>" <file> [<file>...]
#
# Environment:
#   TELEGRAM_BOT_TOKEN    bot token from @BotFather (required; skipped when empty)
#   TELEGRAM_CHAT_ID      target chat, default @vyme_agent (the public group)
#   TELEGRAM_THREAD_ID    topic id inside the group (2 = debug, 3 = release)
#   TELEGRAM_FALLBACK_URL link sent when a file is larger than the Bot API limit
#
# The step never fails the build: a Telegram outage only prints a warning.
set -uo pipefail

caption="${1:-}"
shift || true
files=("$@")

TELEGRAM_CHAT_ID="${TELEGRAM_CHAT_ID:-@vyme_agent}"
TELEGRAM_THREAD_ID="${TELEGRAM_THREAD_ID:-}"
TELEGRAM_FALLBACK_URL="${TELEGRAM_FALLBACK_URL:-}"
API="https://api.telegram.org/bot${TELEGRAM_BOT_TOKEN:-}"

# The Bot API refuses documents above 50 MB; stay just below it.
MAX_BYTES=$((49 * 1024 * 1024))

if [[ -z "${TELEGRAM_BOT_TOKEN:-}" ]]; then
  echo "::warning::TELEGRAM_BOT_TOKEN is not set; skipping the Telegram upload."
  exit 0
fi

thread_args=()
if [[ -n "$TELEGRAM_THREAD_ID" ]]; then
  thread_args=(-F "message_thread_id=${TELEGRAM_THREAD_ID}")
fi

send_text() {
  local text="$1"
  curl -sS --max-time 60 -o /tmp/tg-response.json \
    -F "chat_id=${TELEGRAM_CHAT_ID}" \
    -F "text=${text}" \
    -F "disable_web_page_preview=true" \
    "${thread_args[@]}" \
    "${API}/sendMessage" || echo "::warning::Telegram sendMessage failed."
}

for file in "${files[@]}"; do
  if [[ ! -f "$file" ]]; then
    echo "::warning::Telegram upload skipped, file not found: $file"
    continue
  fi
  name="$(basename "$file")"
  size="$(stat -c%s "$file")"

  if (( size > MAX_BYTES )); then
    echo "::warning::${name} is larger than 49 MB; sending a link instead."
    text="${caption}"
    [[ -n "$text" ]] && text="${text}"$'\n'
    text="${text}${name} ($(( size / 1024 / 1024 )) MB) is too large for Telegram."
    if [[ -n "$TELEGRAM_FALLBACK_URL" ]]; then
      text="${text}"$'\n'"${TELEGRAM_FALLBACK_URL}"
    fi
    send_text "$text"
    continue
  fi

  echo "Uploading ${name} ($(( size / 1024 / 1024 )) MB) to ${TELEGRAM_CHAT_ID} topic ${TELEGRAM_THREAD_ID:-none}"
  if curl -sS --max-time 300 -o /tmp/tg-response.json \
      -F "chat_id=${TELEGRAM_CHAT_ID}" \
      -F "document=@${file}" \
      -F "caption=${caption}" \
      "${thread_args[@]}" \
      "${API}/sendDocument"; then
    echo "Telegram answered: $(head -c 200 /tmp/tg-response.json)"
  else
    echo "::warning::Telegram sendDocument failed for ${name}."
  fi
done
