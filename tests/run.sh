#!/usr/bin/env bash
set -euo pipefail
project_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
test_build="$(mktemp -d)"
trap 'rm -rf -- "$test_build"' EXIT
sources="$project_root/android/app/src/main/kotlin/dev/calibox/android"
kotlinc -include-runtime -d "$test_build/regression.jar" \
    "$sources/AtomicFiles.kt" \
    "$sources/ControllerParser.kt" \
    "$sources/CoreReadiness.kt" \
    "$sources/Routes.kt" \
    "$sources/app/PendingLogs.kt" \
    "$sources/app/SelectionQueue.kt" \
    "$sources/app/LatencyResults.kt" \
    "$sources/app/RelayNames.kt" \
    "$sources/app/ProfileDownload.kt" \
    "$sources/app/Palette.kt" \
    "$sources/app/Dialers.kt" \
    "$sources/app/Profiles.kt" \
    "$sources/app/PagerMotion.kt" \
    "$sources/app/QueryFilter.kt" \
    "$project_root/tests/kotlin/dev/calibox/android/app/RegressionTests.kt"
java -cp "$test_build/regression.jar" dev.calibox.android.app.RegressionTests
python3 -m unittest discover -s "$project_root/tests" -p 'test_*.py'
