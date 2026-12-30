#!/usr/bin/env bash
# Parses every .tla file, then model checks every MC*.cfg against the .tla file of the same name.
#
#   ./check.sh                      check everything under specs/
#   ./check.sh specs/updatestream   check one directory
#
# Needs a JDK, curl and sha256sum. TLC_TIMEOUT limits each model (default 5m).
set -euo pipefail

TLA_VERSION=1.8.0
TLA_SHA256=660e7b331afbf57249801377f8352d12d953c838bf94e1dedd6b4c42bc6766c8

root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
build="$root/build"
jar="$build/tla2tools-$TLA_VERSION.jar"
specs="$(cd "${1:-$root/specs}" && pwd)"

verify_jar() { echo "$TLA_SHA256  $1" | sha256sum --check --status; }

mkdir -p "$build"
if ! { [[ -f "$jar" ]] && verify_jar "$jar"; }; then
  echo "Downloading tla2tools $TLA_VERSION"
  curl -fsSL --retry 3 -o "$jar.tmp" \
    "https://github.com/tlaplus/tlaplus/releases/download/v$TLA_VERSION/tla2tools.jar"
  verify_jar "$jar.tmp" || { echo "Checksum mismatch for tla2tools $TLA_VERSION" >&2; exit 1; }
  mv "$jar.tmp" "$jar"
fi

mapfile -t modules < <(find "$specs" -name '*.tla' | sort)
mapfile -t models < <(find "$specs" -name 'MC*.cfg' | sort)
if (( ${#modules[@]} == 0 || ${#models[@]} == 0 )); then
  echo "Expected at least one .tla file and one MC*.cfg under $specs" >&2
  exit 1
fi

failed=()

# Both tools resolve EXTENDS relative to the working directory, so run them next to the spec.
for module in "${modules[@]}"; do
  echo "==> Parse ${module#"$specs"/}"
  # Without -error-codes, SANY exits 0 on semantic errors such as an undefined operator.
  (cd "$(dirname "$module")" &&
    java -cp "$jar" tla2sany.SANY -error-codes "$(basename "$module")") ||
    failed+=("parse ${module#"$specs"/}")
done

for model in "${models[@]}"; do
  name="$(basename "$model" .cfg)"
  echo "==> Model check ${model#"$specs"/}"
  (cd "$(dirname "$model")" &&
    timeout "${TLC_TIMEOUT:-5m}" java -XX:+UseParallelGC -cp "$jar" tlc2.TLC \
      -workers auto -noGenerateSpecTE -metadir "$build/states/$name" \
      -config "$name.cfg" "$name.tla") ||
    failed+=("model check ${model#"$specs"/} (exit $?)")
done

if (( ${#failed[@]} > 0 )); then
  printf 'FAILED: %s\n' "${failed[@]}" >&2
  exit 1
fi
echo "OK: parsed ${#modules[@]} modules, checked ${#models[@]} models"
