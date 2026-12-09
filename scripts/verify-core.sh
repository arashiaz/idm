#!/usr/bin/env bash
# Compiles the dependency-free core module with the standalone Kotlin compiler and
# runs its self-test. No Gradle, no Maven, no Android SDK required.
set -euo pipefail
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$REPO_ROOT/scripts/toolchain-env.sh"

OUT="$REPO_ROOT/.toolchain/build"
mkdir -p "$OUT"
SRC=(
  $(find "$REPO_ROOT/android/core/src/main/kotlin" -name '*.kt')
  "$REPO_ROOT/android/core/src/test/kotlin/ir/idm/core/CoreSelfTest.kt"
)

echo "compiling ${#SRC[@]} Kotlin files with $("$KOTLINC" -version 2>&1 | head -1)"
"$KOTLINC" "${SRC[@]}" -include-runtime -d "$OUT/core-selftest.jar" 2>&1 | grep -v '^warning: ' || true
echo "running self-test..."
java -jar "$OUT/core-selftest.jar"
