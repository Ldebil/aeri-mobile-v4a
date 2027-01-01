#!/usr/bin/env bash
# Safely remove generated Gradle/Android build output from an Aeri/ViPER4Aeri checkout.
# Default mode is DRY-RUN. Pass --apply to actually delete the listed paths.
set -Eeuo pipefail

MODE="dry-run"
if [[ "${1:-}" == "--apply" ]]; then
  MODE="apply"
elif [[ $# -gt 0 ]]; then
  echo "Usage: $0 [--apply]" >&2
  exit 2
fi

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)" || {
  echo "ERROR: run this script from inside the Git working tree." >&2
  exit 1
}
cd "$ROOT"

if [[ "$ROOT" == "/" || -z "$ROOT" ]]; then
  echo "ERROR: unsafe project path." >&2
  exit 1
fi

echo "Project: $ROOT"
echo "Mode:    $MODE"
echo
echo "Git status (cleanup will NOT modify tracked source files):"
git status --short || true
echo

# Exact generated cache directories at the project root.
paths=(
  "$ROOT/.gradle"
  "$ROOT/.kotlin"
  "$ROOT/.cxx"
  "$ROOT/.externalNativeBuild"
)

# Android/Gradle module build output directories only (not arbitrary directories
# named 'build-viperdsp-*', source folders, backups, or the Git repository).
while IFS= read -r -d '' dir; do
  paths+=("$dir")
done < <(find "$ROOT" -mindepth 2 -maxdepth 4 -type d -name build \
          -not -path "$ROOT/.git/*" -prune -print0 2>/dev/null)

# Deduplicate and retain only paths that currently exist.
declare -A seen=()
clean_paths=()
for path in "${paths[@]}"; do
  [[ -e "$path" ]] || continue
  [[ -n "${seen[$path]:-}" ]] && continue
  seen[$path]=1
  clean_paths+=("$path")
done

if [[ ${#clean_paths[@]} -eq 0 ]]; then
  echo "No known generated build/cache directories found."
  exit 0
fi

echo "The following directories will be removed:"
for path in "${clean_paths[@]}"; do
  printf '  - %s\n' "${path#"$ROOT"/}"
done

echo
echo "Intentionally preserved: .git, all source files, Gradle wrapper, ViPERDSP,
build-viperdsp-arm64-v8a, docs, licenses, backups, and local.properties."

if [[ "$MODE" != "apply" ]]; then
  echo
echo "DRY-RUN only; nothing was deleted. Review the list, then run:"
  echo "  bash $(basename "$0") --apply"
  exit 0
fi

echo
echo "Removing generated directories..."
for path in "${clean_paths[@]}"; do
  rm -rf -- "$path"
  printf '  removed %s\n' "${path#"$ROOT"/}"
done

echo
echo "Cleanup complete. Git status after cleanup:"
git status --short || true
echo
echo "Next: ./gradlew assembleRelease"
echo "Then locate the ARM64 APK with:"
echo "  find . -type f -path '*/outputs/apk/*' -name '*.apk' -print"
