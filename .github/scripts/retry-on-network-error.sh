#!/usr/bin/env bash
# Runs a command and retries it ONLY when it failed on a transient network / dependency-download
# error, e.g. Maven Central answering 429 Too Many Requests while Gradle resolves the buildscript
# classpath. Any other failure (compile error, failing test, bad config) fails straight away with
# the command's own exit code, so real breakages are never masked or slowed down.
#
# Usage: .github/scripts/retry-on-network-error.sh <command> [args...]
# Env:   RETRY_ATTEMPTS       total attempts, default 5 (waits 30s, 60s, 120s, 240s = 7.5 min)
#        RETRY_DELAY_SECONDS  wait before the first retry, doubled after each, default 30
set -uo pipefail

if [ "$#" -eq 0 ]; then
  echo "usage: $0 <command> [args...]" >&2
  exit 2
fi

attempts="${RETRY_ATTEMPTS:-5}"
delay="${RETRY_DELAY_SECONDS:-30}"

# Signatures of failures worth retrying: Gradle dependency resolution against a remote repository,
# plus registry/network errors from `docker pull`.
transient='Received status code (429|5[0-9][0-9]) from server'
transient+='|Could not (GET|HEAD) '"'"'https?://'
transient+='|Could not resolve all (artifacts|files|dependencies) for configuration'
transient+='|Failed to list versions for'
transient+='|Connect(ion)? timed out|Read timed out|Connection reset'
transient+='|toomanyrequests|TLS handshake timeout|i/o timeout'

log="$(mktemp)"
trap 'rm -f "$log"' EXIT

status=0
for ((attempt = 1; attempt <= attempts; attempt++)); do
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if ! grep -qE "$transient" "$log"; then
    exit "$status"
  fi
  if ((attempt < attempts)); then
    echo "::warning::Transient network/dependency error (attempt ${attempt}/${attempts}), retrying in ${delay}s: $*"
    sleep "$delay"
    delay=$((delay * 2))
  fi
done

echo "::error::Still failing on transient network/dependency errors after ${attempts} attempts: $*"
exit "$status"
