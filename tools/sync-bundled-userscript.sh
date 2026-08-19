#!/usr/bin/env bash
#
# Refresh the userscript bundled into the APK from the public source of truth.
#
# Deliberately NOT a Gradle task. A build that reaches the network is a build that fails on a
# plane, produces a different APK from the same commit, and hides which userscript version a
# given artifact actually shipped. Bundling is a decision someone makes and commits; this
# script is how they make it.
#
#   ./tools/sync-bundled-userscript.sh          # fetch, validate, write, print the version
#   ./tools/sync-bundled-userscript.sh --check  # report drift, change nothing (exit 1 if stale)
#
# After a real sync: run the unit tests (they validate the bundled asset) and commit the
# result. The app also updates itself at runtime, so this only moves the floor a fresh install
# starts from.
set -euo pipefail

URL="https://raw.githubusercontent.com/GetsEclectic/claude-code-mobile-userscript/main/claude-code-mobile.user.js"

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
target="${script_dir}/../app/src/main/assets/claude-code-mobile.user.js"

check_only=0
if [[ "${1:-}" == "--check" ]]; then
  check_only=1
elif [[ $# -gt 0 ]]; then
  echo "usage: $(basename "$0") [--check]" >&2
  exit 2
fi

read_version() {
  # The @version line from a userscript metadata block, or empty.
  sed -n 's|^//[[:space:]]*@version[[:space:]]\+\([^[:space:]]\+\).*$|\1|p' "$1" | head -n 1
}

tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT

echo "fetching $URL"
curl --fail --silent --show-error --location --max-time 60 "$URL" -o "$tmp"

# The same gates UserscriptValidator applies at runtime, applied here so a bad fetch never
# reaches the working tree in the first place. A captive portal or a 404 body is the realistic
# failure, and it is small and starts with "<".
bytes="$(wc -c < "$tmp" | tr -d '[:space:]')"
if [[ "$bytes" -lt 51200 ]]; then
  echo "refusing: downloaded ${bytes} bytes, too small to be the userscript" >&2
  exit 1
fi
if ! head -c 32 "$tmp" | grep -q '^// ==UserScript=='; then
  echo "refusing: response does not start with the userscript header" >&2
  head -c 200 "$tmp" >&2
  echo >&2
  exit 1
fi
if ! grep -q '^//[[:space:]]*@match[[:space:]]\+https://claude\.ai/code' "$tmp"; then
  echo "refusing: no @match for https://claude.ai/code" >&2
  exit 1
fi

new_version="$(read_version "$tmp")"
if [[ -z "$new_version" ]]; then
  echo "refusing: no @version line in the downloaded script" >&2
  exit 1
fi

old_version="unknown"
if [[ -f "$target" ]]; then
  old_version="$(read_version "$target")"
fi

if [[ -f "$target" ]] && cmp -s "$tmp" "$target"; then
  echo "already current: ${old_version} (${bytes} bytes)"
  exit 0
fi

if [[ "$check_only" == "1" ]]; then
  echo "STALE: bundled ${old_version}, upstream ${new_version} (${bytes} bytes)"
  exit 1
fi

cp "$tmp" "$target"
echo "updated: ${old_version} -> ${new_version} (${bytes} bytes)"
echo "next: run the unit tests (they validate this asset), then commit it"
