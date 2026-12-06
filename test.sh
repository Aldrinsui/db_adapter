#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
"$ROOT_DIR/build.sh"

TEST_CLASSES="$ROOT_DIR/build/test-classes"
rm -rf "$TEST_CLASSES"
mkdir -p "$TEST_CLASSES"

find "$ROOT_DIR/src/test/java" -name "*.java" > "$ROOT_DIR/build/test-sources.txt"
javac --release 17 -encoding UTF-8 -cp "$ROOT_DIR/build/classes" -d "$TEST_CLASSES" @"$ROOT_DIR/build/test-sources.txt"
rm -f "$ROOT_DIR/build/test-sources.txt"

java -cp "$TEST_CLASSES:$ROOT_DIR/build/classes" com.dbbackup.AllTests
