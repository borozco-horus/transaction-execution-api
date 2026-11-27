#!/usr/bin/env bash
# Single verification entry point. Runs from the project root regardless of the caller's directory.
# Not configured yet: formatting, lint, architecture checks and integration tests.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

missing=()
[[ -f pom.xml ]] || missing+=("pom.xml")
[[ -x mvnw ]] || missing+=("mvnw (executable Maven wrapper)")

if (( ${#missing[@]} > 0 )); then
  echo "verify: FAILED - project not set up. Missing in $root: ${missing[*]}" >&2
  exit 1
fi

./mvnw -B verify
