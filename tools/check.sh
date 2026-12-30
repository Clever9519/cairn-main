#!/usr/bin/env bash
# Full check:   tools/check.sh
# Quick check:  tools/check.sh quick "*BackupModelTest" "*SourceTest"
# Output goes to build/check.log; only a short summary is printed.
cd "$(dirname "$0")/.." || exit 2
mkdir -p build
LOG=build/check.log

if [ "$1" = "quick" ]; then
  shift
  args=(:shared:jvmTest)
  for p in "$@"; do args+=(--tests "$p"); done
  args+=(:androidApp:compileDebugKotlin)
else
  args=(check)
fi

start=$(date +%s)
./gradlew "${args[@]}" --console=plain >"$LOG" 2>&1
code=$?
secs=$(( $(date +%s) - start ))

# Count tests from the latest XML reports (a cached run keeps the earlier results).
tests=$(find shared/build/test-results -name 'TEST-*.xml' 2>/dev/null \
  | xargs -r grep -h -o -m1 '<testsuite [^>]*tests="[0-9]*"' 2>/dev/null \
  | sed 's/.*tests="\([0-9]*\)".*/\1/' | awk '{s+=$1} END {print s+0}')

if [ $code -eq 0 ]; then
  echo "PASSED in ${secs}s, ${tests} tests (log: $LOG)"
else
  echo "FAILED (exit $code) in ${secs}s, ${tests} tests (log: $LOG)"
  {
    grep -E '^> Task .* FAILED' "$LOG"
    grep -E ' FAILED$' "$LOG" | grep -v '^> Task'
    grep -E '^e: |error:|Exception|AssertionError|What went wrong' -A1 "$LOG" | head -20
  } | awk '!seen[$0]++' | head -40
fi
exit $code
