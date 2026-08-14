#!/usr/bin/env bash
# build-jar.sh
# Builds the AMF OAS3 fork assembly jar from the repository source and
# places it inside this skill's own tools/ directory
# (.github/skills/raml-to-oas3/tools/amf-oas3-fork.jar).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../../.." && pwd)"
TOOLS_DIR="$SCRIPT_DIR/tools"

mkdir -p "$TOOLS_DIR"

echo "Building AMF OAS3 fork jar from $REPO_ROOT ..."
(cd "$REPO_ROOT" && sbt -Dfile.encoding=UTF-8 cliJVM/assembly)

BUILT_JAR="$(find "$REPO_ROOT" -maxdepth 1 -name 'amf-*.jar' -print -quit)"
if [[ -z "$BUILT_JAR" ]]; then
  echo "❌ Error: could not find built jar (amf-*.jar) at repo root after assembly."
  exit 1
fi

cp "$BUILT_JAR" "$TOOLS_DIR/amf-oas3-fork.jar"
echo "✅ Jar built and placed at $TOOLS_DIR/amf-oas3-fork.jar"
