#!/bin/bash
# Standalone regression tests for tokenizer and ruby extraction, compiled
# manually outside java/ (no Gradle, no test classes in the APK).
# Usage: bash tests/run-tests.sh
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SDK_JAR=${ANDROID_JAR:-${SDK_JAR:-$HOME/android-sdk/android-36/android.jar}}
if [ ! -f "$SDK_JAR" ]; then
  echo "android.jar not found at $SDK_JAR (set ANDROID_JAR)" >&2
  exit 1
fi
OUT=$(mktemp -d "${TMPDIR:-/tmp}/mokuroku-tests.XXXXXX")
trap 'rm -rf "$OUT"' EXIT
mkdir -p "$OUT/app" "$OUT/tests"

echo "1/3 Compile app sources"
javac --release 8 -encoding UTF-8 -Xlint:-options -nowarn \
  -classpath "$SDK_JAR" -d "$OUT/app" \
  $(find "$ROOT/java" -name '*.java') \
  "$ROOT/tests/stubs/com/buddyapps/jepubvocab/R.java"

echo "2/3 Compile standalone tests with minimal Android stubs"
javac --release 8 -encoding UTF-8 -Xlint:-options -nowarn \
  -classpath "$OUT/app" -d "$OUT/tests" \
  "$ROOT/tests/stubs/android/content/Context.java" \
  "$ROOT/tests/stubs/android/content/res/AssetManager.java" \
  "$ROOT/tests/src/com/buddyapps/jepubvocab/TokenizerRegressionTest.java" \
  "$ROOT/tests/src/com/buddyapps/jepubvocab/RubyRegressionTest.java"

echo "3/3 Run regression tests"
java -Dmokuroku.assets="$ROOT/assets" \
  -cp "$OUT/tests:$OUT/app" \
  com.buddyapps.jepubvocab.TokenizerRegressionTest
java -Dmokuroku.assets="$ROOT/assets" \
  -cp "$OUT/tests:$OUT/app:$SDK_JAR" \
  com.buddyapps.jepubvocab.RubyRegressionTest
