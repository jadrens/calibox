#!/usr/bin/env bash
set -euo pipefail
project_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
test_build="$(mktemp -d)"
trap 'rm -rf -- "$test_build"' EXIT
sources="$project_root/android/app/src/main/kotlin/dev/calibox/android"

if command -v kotlinc >/dev/null 2>&1; then
    kotlinc -include-runtime -d "$test_build/regression.jar" \
        "$project_root/tests/kotlin/org/json/JsonShim.kt" \
        "$project_root/tests/kotlin/dev/calibox/android/TestStubs.kt" \
        "$sources/AtomicFiles.kt" \
        "$sources/ControllerParser.kt" \
        "$sources/CoreApi.kt" \
        "$sources/CoreReadiness.kt" \
        "$sources/DozePolicy.kt" \
        "$sources/GeoDownloadState.kt" \
        "$sources/MemoryTrimPolicy.kt" \
        "$sources/ProfileCheckCache.kt" \
        "$sources/Routes.kt" \
        "$sources/SocketProtectRetry.kt" \
        "$sources/StatusMonitorPolicy.kt" \
        "$sources/TileStatePolicy.kt" \
        "$sources/UnderlyingNetworkTracker.kt" \
        "$project_root/tests/kotlin/dev/calibox/android/VpnLifecycleCases.kt" \
        "$sources/VpnLifecyclePolicy.kt" \
        "$sources/app/BackupCrypto.kt" \
        "$sources/app/Brands.kt" \
        "$sources/app/CaptureFormat.kt" \
        "$sources/app/Controller.kt" \
        "$sources/app/Dialers.kt" \
        "$sources/app/HistoryMath.kt" \
        "$sources/app/LatencyResults.kt" \
        "$sources/app/NetworkSwitchRules.kt" \
        "$sources/app/NodeHealth.kt" \
        "$sources/app/NodeLabel.kt" \
        "$sources/app/PagerMotion.kt" \
        "$sources/app/Palette.kt" \
        "$sources/app/PendingLogs.kt" \
        "$sources/app/PowerLogic.kt" \
        "$sources/app/ProfileDownload.kt" \
        "$sources/app/Profiles.kt" \
        "$sources/app/QueryFilter.kt" \
        "$sources/app/RelayNames.kt" \
        "$sources/app/Root.kt" \
        "$sources/app/SelectionQueue.kt" \
        "$sources/app/Stun.kt" \
        "$project_root/tests/kotlin/dev/calibox/android/AndroidStartRegressionTests.kt" \
        "$project_root/tests/kotlin/dev/calibox/android/VpnLifecycleRegressionTests.kt" \
        "$project_root/tests/kotlin/dev/calibox/android/app/ExtendedRegressionTests.kt" \
        "$project_root/tests/kotlin/dev/calibox/android/app/RegressionTests.kt"
    java -cp "$test_build/regression.jar" dev.calibox.android.app.RegressionTests
elif [[ "${CI:-}" == "true" ]]; then
    echo "error: kotlinc is required in CI" >&2
    exit 1
else
    echo "note: kotlinc not found on PATH; skipping standalone Kotlin compilation locally" >&2
fi

python3 -m unittest discover -s "$project_root/tests" -p 'test_*.py'
