#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT_DIR"

BUILD_DIR="$(mktemp -d)"
trap 'rm -rf "$BUILD_DIR"' EXIT

echo "==> Compiling Java 21 ConfigAuditor CLI and tests (-Xlint:all -Werror)..."
javac -Xlint:all -Werror -d "$BUILD_DIR" \
  tool/src/main/java/dev/prodrescue/checklist/ConfigAuditor.java \
  tool/src/main/java/dev/prodrescue/checklist/Cli.java \
  tool/src/test/java/dev/prodrescue/checklist/ConfigAuditorTest.java

echo "==> Running unit tests..."
java -cp "$BUILD_DIR" dev.prodrescue.checklist.ConfigAuditorTest

echo ""
echo "==> CLI Demo 1: Auditing configs/application-prod-good.yml (expect exit 0)"
java -cp "$BUILD_DIR" dev.prodrescue.checklist.Cli --strict configs/application-prod-good.yml

echo "==> CLI Demo 2: Auditing configs/application-prod-risky.yml (expect exit 1)"
set +e
java -cp "$BUILD_DIR" dev.prodrescue.checklist.Cli configs/application-prod-risky.yml
RISKY_EXIT=$?
set -e

if [ "$RISKY_EXIT" -ne 1 ]; then
  echo "ERROR: Expected exit code 1 for risky config, got $RISKY_EXIT"
  exit 1
fi

echo "==> All checks passed."
