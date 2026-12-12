#!/usr/bin/env bash
# Turns a failed Gradle run into a few GitHub annotations and a job summary, so the cause is
# visible on the run's page without downloading the logs: compiler errors, failed tests, lint errors.
log="$1"; build="$2"
note() { # one annotation; newlines encoded as GitHub expects
  local title="$1" body="$2"
  [ -z "$body" ] && return
  body="${body//'%'/'%25'}"; body="${body//$'\n'/'%0A'}"; body="${body//$'\r'/}"
  echo "::error title=${title}::${body}"
}
{
  echo "## Failure summary"
  echo '```'
  grep -E "^e: |What went wrong|FAILED|Lint found|error:|Exception" "$log" 2>/dev/null | head -60
  echo '```'
} >> "$GITHUB_STEP_SUMMARY"

note "Gradle" "$(grep -A6 'What went wrong' "$log" 2>/dev/null | head -14)"
note "Kotlin compiler" "$(grep -E '^e: ' "$log" 2>/dev/null | head -15)"

# Failed tests (JVM and instrumented JUnit XML) and lint errors.
here="$(dirname "$0")"
mapfile -d '' tests < <(find "$build" -name 'TEST-*.xml' -print0 2>/dev/null)
[ ${#tests[@]} -gt 0 ] && note "Failed tests" "$(python3 "$here/failed_tests.py" "${tests[@]}")"
mapfile -d '' lints < <(find "$build" -name 'lint-results-*.xml' -print0 2>/dev/null)
[ ${#lints[@]} -gt 0 ] && note "Lint errors" "$(python3 "$here/lint_errors.py" "${lints[@]}")"
exit 0
