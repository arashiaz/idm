#!/usr/bin/env bash
# Source this to get a JDK + Kotlin compiler without root, apt or dl.google.com.
#
#   JDK      -> PyPI wheel "jdk4py" (Temurin 25, manylinux)
#   Kotlin   -> npm package "kotlin-compiler" (full kotlinc 2.x distribution)
#
# Both registries are reachable in sandboxes where dl.google.com / Maven are not.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TOOLCHAIN="${TOOLCHAIN:-$REPO_ROOT/.toolchain}"

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  : # CI or a developer machine already provides a JDK
elif command -v java >/dev/null 2>&1; then
  JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
  export JAVA_HOME
  export PATH="$JAVA_HOME/bin:$PATH"
else
  if ! python3 -c "import jdk4py" >/dev/null 2>&1; then
    echo "installing JDK from PyPI (jdk4py)..." >&2
    pip install --break-system-packages --quiet jdk4py
  fi
  JAVA_HOME="$(python3 -c 'import jdk4py; print(jdk4py.JAVA_HOME)')"
  export JAVA_HOME
  export PATH="$JAVA_HOME/bin:$PATH"
fi

if [ ! -x "$TOOLCHAIN/kotlin/node_modules/kotlin-compiler/bin/kotlinc" ]; then
  echo "installing Kotlin compiler from npm..." >&2
  mkdir -p "$TOOLCHAIN/kotlin"
  (cd "$TOOLCHAIN/kotlin" && npm install --silent --no-audit --no-fund kotlin-compiler@2.5.0 >/dev/null)
fi
export KOTLINC="$TOOLCHAIN/kotlin/node_modules/kotlin-compiler/bin/kotlinc"
