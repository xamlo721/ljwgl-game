#!/usr/bin/env bash
# Проверка документации Sapphire Engine: относительные ссылки, legacy-утверждения
# и согласованность числа тестов с docs/engine/status.md и отчётами surefire.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
exec python3 "$ROOT/scripts/check_docs.py" "$ROOT"
