#!/usr/bin/env bash
# Fails if a migration that exists at the merge base was modified, deleted or renamed.
# Adding new migration files is allowed. Usage: scripts/check-migrations.sh [base-ref]
# (default origin/main). The comparison covers the working tree, so it also works before commit.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

base_ref="${1:-origin/main}"
migrations="src/main/resources/db/migration"

if ! base="$(git merge-base "$base_ref" HEAD 2>/dev/null)"; then
  echo "check-migrations: FAILED - no merge base between '$base_ref' and HEAD" >&2
  exit 2
fi

# Captured first so that a git failure stops the script under set -e.
changes="$(git diff --name-status -M "$base" -- "$migrations")"
untracked="$(git ls-files --others --exclude-standard -- "$migrations")"

violations=()
added=()
while IFS=$'\t' read -r status path renamed_to; do
  [[ -z "$status" ]] && continue
  case "$status" in
    A) added+=("$path") ;;
    M) violations+=("modified: $path") ;;
    D) violations+=("deleted: $path") ;;
    R*) violations+=("renamed: $path -> $renamed_to") ;;
    *) violations+=("changed ($status): $path") ;;
  esac
done <<< "$changes"

while IFS= read -r path; do
  [[ -n "$path" ]] && added+=("$path")
done <<< "$untracked"

if (( ${#violations[@]} > 0 )); then
  echo "check-migrations: FAILED - published migrations must not change (base ${base:0:12}):" >&2
  printf '  %s\n' "${violations[@]}" >&2
  echo "Add a new migration instead." >&2
  exit 1
fi

echo "check-migrations: OK (base ${base:0:12}, ${#added[@]} new migration file(s))"
if (( ${#added[@]} > 0 )); then
  printf '  added: %s\n' "${added[@]}"
fi
