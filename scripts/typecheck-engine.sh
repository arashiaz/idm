#!/usr/bin/env bash
# Type-checks the Android engine/network code against tiny OkHttp/coroutines stubs.
# Not a substitute for a real Gradle build (that needs the Android SDK + Google Maven),
# but it catches real type errors in the logic we ported.
set -euo pipefail
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$REPO_ROOT/scripts/toolchain-env.sh"

OUT="$REPO_ROOT/.toolchain/build/engine-check"
rm -rf "$OUT" && mkdir -p "$OUT"

SRC=(
  $(find "$REPO_ROOT/android/tooling/stubs" -name '*.kt')
  $(find "$REPO_ROOT/android/core/src/main/kotlin" -name '*.kt')
  $(find "$REPO_ROOT/android/app/src/main/java/ir/idm/app/net" -name '*.kt')
  $(find "$REPO_ROOT/android/app/src/main/java/ir/idm/app/engine" -name '*.kt')
)

echo "type-checking ${#SRC[@]} files (engine + net + core)"
"$KOTLINC" "${SRC[@]}" -d "$OUT" -nowarn
echo "OK: engine and network layer type-check cleanly"
