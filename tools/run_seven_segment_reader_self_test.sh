#!/usr/bin/env bash
# Tests the seven-segment reader used for weight and blood pressure scanning.
# Usage: sh tools/run_seven_segment_reader_self_test.sh [folder-of-real-photos]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
KOTLINC="${KOTLINC:-kotlinc}"
"$KOTLINC" -nowarn \
  app/src/main/java/com/vitalink/app/util/SevenSegmentReader.kt \
  app/src/main/java/com/vitalink/app/util/SevenSegmentBpRecognizerCore.kt \
  tools/SevenSegmentReaderSelfTest.kt \
  -include-runtime -d "$TMP/seven-seg-reader-test.jar" 2>&1 | grep -v "^warning" || true
java -Djava.awt.headless=true -jar "$TMP/seven-seg-reader-test.jar" "$@"
