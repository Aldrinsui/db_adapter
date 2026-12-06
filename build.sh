#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_CLASSES="$ROOT_DIR/build/classes"
OUT_JAR="$ROOT_DIR/build/db-backup.jar"

rm -rf "$OUT_CLASSES"
mkdir -p "$OUT_CLASSES"

find "$ROOT_DIR/src/main/java" -name "*.java" > "$ROOT_DIR/build/sources.txt"
javac --release 17 -encoding UTF-8 -d "$OUT_CLASSES" @"$ROOT_DIR/build/sources.txt"
jar --create --file "$OUT_JAR" --main-class com.dbbackup.Main -C "$OUT_CLASSES" .
rm -f "$ROOT_DIR/build/sources.txt"

echo "Built $OUT_JAR"
