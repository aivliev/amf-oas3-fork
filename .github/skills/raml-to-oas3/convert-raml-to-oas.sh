#!/usr/bin/env bash
# convert-raml-to-oas.sh
# Converts a RAML 1.0 ZIP archive to an OpenAPI 3.0 JSON file.
#
# Usage:
#   ./scripts/convert-raml-to-oas.sh <raml-zip> [output-file] [oas-format] [output-mime]
#
# Examples:
#   ./scripts/convert-raml-to-oas.sh input/exp-gk-omnipos-1.0.33-raml.zip
#   ./scripts/convert-raml-to-oas.sh input/exp-gk-omnipos-1.0.33-raml.zip output/omnipos-oas3.json
#   ./scripts/convert-raml-to-oas.sh input/exp-gk-omnipos-1.0.33-raml.zip output/omnipos-oas3.yaml "OAS 3.0" "application/yaml"
set -euo pipefail

# Check prerequisites before proceeding
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ ! -f "$SCRIPT_DIR/check-prerequisites.sh" ]]; then
  echo "Error: check-prerequisites.sh not found"
  exit 1
fi
bash "$SCRIPT_DIR/check-prerequisites.sh" || exit 1

INPUT_ZIP="${1:?Usage: $0 <raml-zip> [output-file] [oas-format] [output-mime]}"
OAS_FORMAT="${3:-OAS 3.0}"
OUT_MIME="${4:-application/json}"

ROOT_DIR="$SCRIPT_DIR"
REPO_ROOT="$(cd "$ROOT_DIR/../../.." && pwd)"

# Resolve input ZIP path (can be relative or absolute)
if [[ "$INPUT_ZIP" = /* ]]; then
  INPUT_ZIP_PATH="$INPUT_ZIP"
else
  INPUT_ZIP_PATH="$REPO_ROOT/$INPUT_ZIP"
fi

# Derive a default output filename from the input zip name
ZIP_BASENAME="$(basename "$INPUT_ZIP" .zip)"
OUT_FILE="${2:-$REPO_ROOT/output/${ZIP_BASENAME}-oas3.json}"

# Resolve output path (can be relative or absolute)
if [[ "$OUT_FILE" != /* ]]; then
  OUT_FILE="$REPO_ROOT/$OUT_FILE"
fi

JAR_PATH="$ROOT_DIR/tools/amf-oas3-fork.jar"

# Create output directory
OUT_DIR="$(dirname "$OUT_FILE")"
mkdir -p "$OUT_DIR"

if [[ ! -f "$JAR_PATH" ]]; then
  echo "AMF jar not found at $JAR_PATH — building it now ..."
  bash "$SCRIPT_DIR/build-jar.sh"
fi

echo "Converting: $INPUT_ZIP_PATH"
echo "Format   : $OAS_FORMAT ($OUT_MIME)"
echo "Output   : $OUT_FILE"

# Always output JSON first, then convert if YAML is requested
TEMP_JSON="${OUT_FILE}.tmp.json"

java -jar "$JAR_PATH" \
  translate "$INPUT_ZIP_PATH" "$TEMP_JSON" \
  --format-in "RAML 1.0" \
  --media-type-in "application/yaml" \
  --format-out "$OAS_FORMAT" \
  --media-type-out "application/json"

# Normalize examples to OAS3 format (wrap in value: {...})
python3 "$SCRIPT_DIR/normalize-examples.py" "$TEMP_JSON" "$OAS_FORMAT" || exit 1

# Convert to YAML if requested
if [[ "$OUT_MIME" == "application/yaml" ]]; then
  if command -v yq &> /dev/null; then
    # Use yq to convert JSON to proper YAML format
    yq -o=yaml '.' "$TEMP_JSON" > "$OUT_FILE"
    rm -f "$TEMP_JSON"
  else
    echo "❌ Error: yq not found. Cannot convert to YAML."
    echo "Install yq: brew install yq (macOS) or apt-get install yq (Linux)"
    exit 1
  fi
else
  mv "$TEMP_JSON" "$OUT_FILE"
fi

echo ""
echo "Done. Output written to: $OUT_FILE"
echo ""
echo "--- Preview (first 30 lines) ---"
head -30 "$OUT_FILE"
