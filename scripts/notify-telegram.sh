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

# Text fields go through --form-string: a plain -F value that starts with "@" (the
# default chat id @vyme_agent does) is read by curl as a file name, which fails with
# "(26) Failed to open/read local data".
thread_args=()
if [[ -n "$TELEGRAM_THREAD_ID" ]]; then
  thread_args=(--form-string "message_thread_id=${TELEGRAM_THREAD_ID}")
fi

# Prints the Bot API answer and warns unless it says "ok":true.
report_answer() {
  local answer
  answer="$(cat /tmp/tg-response.json 2>/dev/null || true)"
  echo "Telegram answered: $(printf '%s' "$answer" | head -c 300)"
  if [[ "$answer" != *'"ok":true'* ]]; then
    echo "::warning::Telegram rejected the request (see the answer above)."
  fi
}

send_text() {
  local text="$1"
  curl -sS --max-time 60 -o /tmp/tg-response.json \
    --form-string "chat_id=${TELEGRAM_CHAT_ID}" \
    --form-string "text=${text}" \
    --form-string "disable_web_page_preview=true" \
    "${thread_args[@]}" \
    "${API}/sendMessage" || echo "::warning::Telegram sendMessage failed."
  report_answer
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
      --form-string "chat_id=${TELEGRAM_CHAT_ID}" \
      -F "document=@${file}" \
      --form-string "caption=${caption}" \
      "${thread_args[@]}" \
      "${API}/sendDocument"; then
    report_answer
  else
    echo "::warning::Telegram sendDocument failed for ${name}."
  fi
done
