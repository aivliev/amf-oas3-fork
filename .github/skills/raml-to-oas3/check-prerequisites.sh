#!/usr/bin/env bash
# check-prerequisites.sh
# Verifies all required tools are installed before running conversions

set -euo pipefail

MISSING=()

# Check Java 17+
if ! command -v java &> /dev/null; then
  MISSING+=("java (Java 17+ required)")
else
  JAVA_VERSION=$(java -version 2>&1 | grep -o 'version "[^"]*"' | head -1)
  echo "✓ Java: $JAVA_VERSION"
fi

# Check sbt (for building jar if needed)
if ! command -v sbt &> /dev/null; then
  MISSING+=("sbt (Scala Build Tool)")
else
  echo "✓ sbt: installed"
fi

# Check yq (for YAML conversion)
if ! command -v yq &> /dev/null; then
  MISSING+=("yq (for YAML output)")
else
  YQ_VERSION=$(yq --version 2>&1 | head -1)
  echo "✓ yq: $YQ_VERSION"
fi

# Report missing prerequisites
if [[ ${#MISSING[@]} -gt 0 ]]; then
  echo ""
  echo "❌ Missing prerequisites:"
  for tool in "${MISSING[@]}"; do
    echo "  - $tool"
  done
  echo ""
  echo "Installation instructions:"
  echo "  macOS (brew):  brew install java sbt yq"
  echo "  Ubuntu/Debian: sudo apt-get install default-jdk sbt yq"
  echo "  Other: visit https://www.java.com, https://www.scala-sbt.org, https://github.com/mikefarah/yq"
  exit 1
else
  echo ""
  echo "✅ All prerequisites installed!"
fi
