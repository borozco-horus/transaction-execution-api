#!/usr/bin/env bash
# Single verification entry point. Runs from the project root regardless of the caller's directory.
# Runs formatting (Spotless), unit and architecture tests (Surefire) and integration tests (Failsafe),
# then fails if a required suite executed zero tests or if any test was skipped.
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

./mvnw -B clean verify

# Prints "<tests> <skipped>" summed over the given Surefire/Failsafe XML reports.
count_reports() {
  local tests=0 skipped=0 header t s
  for report in "$@"; do
    [[ -f "$report" ]] || continue
    header="$(grep -m1 -o '<testsuite [^>]*>' "$report")"
    t="$(sed -n 's/.* tests="\([0-9]*\)".*/\1/p' <<<"$header")"
    s="$(sed -n 's/.* skipped="\([0-9]*\)".*/\1/p' <<<"$header")"
    tests=$((tests + ${t:-0}))
    skipped=$((skipped + ${s:-0}))
  done
  echo "$tests $skipped"
}

shopt -s nullglob
architecture_reports=(target/surefire-reports/TEST-*ArchitectureTest.xml)
unit_reports=()
for report in target/surefire-reports/TEST-*.xml; do
  [[ "$report" == *ArchitectureTest.xml ]] || unit_reports+=("$report")
done
integration_reports=(target/failsafe-reports/TEST-*.xml)
shopt -u nullglob

read -r unit_tests unit_skipped <<<"$(count_reports "${unit_reports[@]}")"
read -r arch_tests arch_skipped <<<"$(count_reports "${architecture_reports[@]}")"
read -r it_tests it_skipped <<<"$(count_reports "${integration_reports[@]}")"

echo "verify: unit=$unit_tests (skipped $unit_skipped), architecture=$arch_tests (skipped $arch_skipped), integration=$it_tests (skipped $it_skipped)"

failures=()

# Unit tests may be absent only while the Spring Boot main class is the only production class.
mapfile -t production_classes < <(find src/main/java -name '*.java')
if (( ${#production_classes[@]} == 1 )) && grep -q '@SpringBootApplication' "${production_classes[0]}"; then
  echo "verify: unit suite not required: the only production class is ${production_classes[0]}"
elif (( unit_tests == 0 )); then
  failures+=("unit suite executed 0 tests but ${#production_classes[@]} production classes exist")
fi

if (( ${#architecture_reports[@]} == 0 )); then
  failures+=("architecture suite not found: no target/surefire-reports/TEST-*ArchitectureTest.xml (was the test class renamed or removed?)")
elif (( arch_tests == 0 )); then
  failures+=("architecture suite executed 0 tests")
fi
(( it_tests > 0 )) || failures+=("integration suite executed 0 tests")

total_skipped=$((unit_skipped + arch_skipped + it_skipped))
(( total_skipped == 0 )) || failures+=("$total_skipped test(s) skipped")

if (( ${#failures[@]} > 0 )); then
  for failure in "${failures[@]}"; do
    echo "verify: FAILED - $failure" >&2
  done
  exit 1
fi

echo "verify: OK"
