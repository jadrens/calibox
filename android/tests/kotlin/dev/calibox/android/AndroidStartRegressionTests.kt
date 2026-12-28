package dev.calibox.android

import java.io.File
import java.nio.file.Files

internal object AndroidStartRegressionTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw AssertionError("FAILED: $message")
    }

    fun runAll() {
        statusMonitorPolicyTests()
        profileCheckCacheTests()
        memoryTrimPolicyTests()
        dozePolicyTests()
        geoDownloadStateTests()
        println("  android-start regressions: StatusMonitorPolicy, ProfileCheckCache, MemoryTrimPolicy, DozePolicy, GeoDownloadState")
    }

    private fun statusMonitorPolicyTests() {
        // Screen off or Doze parks the monitor with -1L delay (0 wakeups, 0 HTTP requests).
        check(StatusMonitorPolicy.shouldPark(screenInteractive = false, deviceIdle = false), "screen off parks monitor")
        check(StatusMonitorPolicy.shouldPark(screenInteractive = true, deviceIdle = true), "Doze parks monitor even if interactive")
        check(!StatusMonitorPolicy.shouldPark(screenInteractive = true, deviceIdle = false), "screen on + non-Doze runs monitor")
        check(
            StatusMonitorPolicy.nextDelayMs(2000L, false, false, true, true, 0) == -1L,
            "screen off delay must be -1L (wait indefinitely)"
        )
        check(
            StatusMonitorPolicy.nextDelayMs(2000L, true, true, true, true, 0) == -1L,
            "Doze delay must be -1L (wait indefinitely)"
        )
        val parkedPlan = StatusMonitorPolicy.planPoll(
            screenInteractive = false,
            deviceIdle = false,
            notificationsVisible = true,
            knownTun = true,
            connsStatsEnabled = true,
            forceConfigSync = true,
            nowElapsedMs = 100_000L,
            lastConfigFetchMs = -1L,
            lastConnectionsFetchMs = -1L,
            idleTicks = 0,
        )
        check(!parkedPlan.shouldPoll && !parkedPlan.fetchConfigs && !parkedPlan.fetchTraffic && !parkedPlan.fetchConnections, "parked plan fetches nothing")

        // Standby (tun == false) never fetches /traffic or /connections and slows to 30s.
        val standbyInitial = StatusMonitorPolicy.planPoll(
            screenInteractive = true,
            deviceIdle = false,
            notificationsVisible = true,
            knownTun = false,
            connsStatsEnabled = true,
            forceConfigSync = false,
            nowElapsedMs = 10_000L,
            lastConfigFetchMs = 5_000L,
            lastConnectionsFetchMs = 5_000L,
            idleTicks = 0,
        )
        check(!standbyInitial.shouldPoll && !standbyInitial.fetchTraffic && !standbyInitial.fetchConnections, "standby skips traffic/conns and skips recent /configs")
        val standbyDue = StatusMonitorPolicy.planPoll(
            screenInteractive = true,
            deviceIdle = false,
            notificationsVisible = true,
            knownTun = false,
            connsStatsEnabled = true,
            forceConfigSync = false,
            nowElapsedMs = 36_000L,
            lastConfigFetchMs = 5_000L,
            lastConnectionsFetchMs = 5_000L,
            idleTicks = 0,
        )
        check(standbyDue.shouldPoll && standbyDue.fetchConfigs && !standbyDue.fetchTraffic && !standbyDue.fetchConnections, "standby only syncs /configs every 30s")
        check(
            StatusMonitorPolicy.nextDelayMs(2000L, true, false, true, false, 0) == StatusMonitorPolicy.STANDBY_POLL_INTERVAL_MS,
            "standby slows poll interval to 30s"
        )

        // Notifications disabled: no UI is viewing metrics -> never fetch /traffic or /connections.
        val hiddenPlan = StatusMonitorPolicy.planPoll(
            screenInteractive = true,
            deviceIdle = false,
            notificationsVisible = false,
            knownTun = true,
            connsStatsEnabled = true,
            forceConfigSync = true,
            nowElapsedMs = 10_000L,
            lastConfigFetchMs = 9_000L,
            lastConnectionsFetchMs = 9_000L,
            idleTicks = 0,
        )
        check(hiddenPlan.shouldPoll && hiddenPlan.fetchConfigs && !hiddenPlan.fetchTraffic && !hiddenPlan.fetchConnections, "hidden notification skips /traffic and /connections")
        check(
            StatusMonitorPolicy.nextDelayMs(2000L, true, false, false, true, 0) == StatusMonitorPolicy.HIDDEN_NOTIF_POLL_INTERVAL_MS,
            "hidden notification slows poll interval to 30s"
        )

        // Active TUN: /configs only every 30s, /connections every 10s, /traffic every tick.
        val activeMid = StatusMonitorPolicy.planPoll(
            screenInteractive = true,
            deviceIdle = false,
            notificationsVisible = true,
            knownTun = true,
            connsStatsEnabled = true,
            forceConfigSync = false,
            nowElapsedMs = 14_000L,
            lastConfigFetchMs = 10_000L,
            lastConnectionsFetchMs = 10_000L,
            idleTicks = 0,
        )
        check(activeMid.shouldPoll && !activeMid.fetchConfigs && activeMid.fetchTraffic && !activeMid.fetchConnections, "active TUN skips /configs and /connections between windows")
        val activeConnsDue = StatusMonitorPolicy.planPoll(
            screenInteractive = true,
            deviceIdle = false,
            notificationsVisible = true,
            knownTun = true,
            connsStatsEnabled = true,
            forceConfigSync = false,
            nowElapsedMs = 20_500L,
            lastConfigFetchMs = 10_000L,
            lastConnectionsFetchMs = 10_000L,
            idleTicks = 0,
        )
        check(activeConnsDue.fetchTraffic && activeConnsDue.fetchConnections && !activeConnsDue.fetchConfigs, "active TUN fetches /connections after 10s")

        // Idle backoff after 3 consecutive zero-traffic/zero-connection ticks.
        var ticks = 0
        repeat(3) { ticks = StatusMonitorPolicy.nextIdleTicks(ticks, 0L, 0L, 0) }
        check(ticks == StatusMonitorPolicy.IDLE_BACKOFF_TICKS, "idle ticks saturate at IDLE_BACKOFF_TICKS")
        check(
            StatusMonitorPolicy.nextDelayMs(2000L, true, false, true, true, ticks) == 6_000L,
            "idle active TUN backs off from 2s to 6s"
        )
        check(StatusMonitorPolicy.nextIdleTicks(ticks, 128L, 0L, 0) == 0, "traffic resets idle ticks")
        check(StatusMonitorPolicy.nextIdleTicks(ticks, 0L, 0L, 1) == 0, "active connection resets idle ticks")
    }

    private fun profileCheckCacheTests() {
        val tmp = Files.createTempDirectory("calibox-check-cache-").toFile()
        try {
            val workDir = File(tmp, "work").apply { mkdirs() }
            val cfg = File(tmp, "compiled.yaml").apply { writeText("port: 7890\nmode: rule\n") }
            val bin = File(tmp, "libcalibox.so").apply { writeText("kernel-v1") }
            val geoIp = File(workDir, "GeoIP.dat").apply { writeText("geoip-v1") }
            val stampFile = File(tmp, "profile_check.stamp")

            val stamp1 = ProfileCheckCache.buildCheckStamp(cfg, bin, workDir)
            check(!ProfileCheckCache.isVerified(stampFile, stamp1), "uncached stamp returns false")

            ProfileCheckCache.recordVerified(stampFile, stamp1)
            check(ProfileCheckCache.isVerified(stampFile, stamp1), "identical config + kernel + geo hits cache")

            // Mutating compiled YAML content (e.g. bad config) invalidates SHA-256 stamp immediately.
            cfg.writeText("port: invalid_yaml: [\n")
            val stampBad = ProfileCheckCache.buildCheckStamp(cfg, bin, workDir)
            check(stampBad != stamp1, "modified config produces different stamp")
            check(!ProfileCheckCache.isVerified(stampFile, stampBad), "bad config never hits old verified stamp")

            // Clearing stamp on failed verification removes cached state.
            ProfileCheckCache.clearVerified(stampFile)
            check(!ProfileCheckCache.isVerified(stampFile, stamp1), "clearVerified removes stamp file")

            // Updating GEO data invalidates geoStamp even though filename is unchanged.
            cfg.writeText("port: 7890\nmode: rule\n")
            val beforeGeo = ProfileCheckCache.buildCheckStamp(cfg, bin, workDir)
            ProfileCheckCache.recordVerified(stampFile, beforeGeo)
            geoIp.writeText("geoip-v2-longer-payload")
            val afterGeo = ProfileCheckCache.buildCheckStamp(cfg, bin, workDir)
            check(afterGeo != beforeGeo, "updated GEO file changes stamp")
            check(!ProfileCheckCache.isVerified(stampFile, afterGeo), "updated GEO invalidates check cache")

            // Updating kernel binary invalidates stamp.
            bin.writeText("kernel-v2-upgraded")
            val afterBin = ProfileCheckCache.buildCheckStamp(cfg, bin, workDir)
            check(afterBin != afterGeo, "updated kernel binary changes stamp")
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun memoryTrimPolicyTests() {
        val mild = MemoryTrimPolicy.plan(MemoryTrimPolicy.TRIM_MEMORY_RUNNING_MODERATE)
        check(!mild.clearIcons && !mild.clearMetadata && !mild.clearOwnerCache, "mild trim keeps caches warm")

        val uiHidden = MemoryTrimPolicy.plan(MemoryTrimPolicy.TRIM_MEMORY_UI_HIDDEN)
        check(uiHidden.clearIcons && !uiHidden.clearMetadata && !uiHidden.clearOwnerCache, "UI_HIDDEN evicts Drawable icon cache only")

        val runningLow = MemoryTrimPolicy.plan(MemoryTrimPolicy.TRIM_MEMORY_RUNNING_LOW)
        check(runningLow.clearIcons && !runningLow.clearMetadata && runningLow.clearOwnerCache, "RUNNING_LOW evicts icons and owner cache")

        val bg = MemoryTrimPolicy.plan(MemoryTrimPolicy.TRIM_MEMORY_BACKGROUND)
        check(bg.clearIcons && bg.clearMetadata && bg.clearOwnerCache, "BACKGROUND clears all caches")

        val critical = MemoryTrimPolicy.plan(MemoryTrimPolicy.TRIM_MEMORY_RUNNING_CRITICAL)
        check(critical.clearIcons && critical.clearMetadata && critical.clearOwnerCache, "RUNNING_CRITICAL clears all caches")
    }

    private fun dozePolicyTests() {
        val policy = DozePolicy(initialIdle = false)
        check(!policy.isIdle() && policy.shouldRotateLog() && policy.logRotateWaitMs() == DozePolicy.LOG_ROTATE_ACTIVE_MS, "active state uses 60s wait and rotates logs")

        // Entering Doze slows wait to 5 min, pauses log rotation, and does NOT trigger recovery.
        val entered = policy.onDeviceIdleChanged(nowIdle = true, nowElapsedMs = 10_000L, coreReady = true)
        check(entered.enteredDoze && !entered.exitedDoze && !entered.triggerNetworkRecovery, "entering Doze does not trigger recovery")
        check(policy.isIdle() && !policy.shouldRotateLog() && policy.logRotateWaitMs() == DozePolicy.LOG_ROTATE_DOZE_MS, "Doze pauses log rotation and widens wait to 5m")

        // Duplicate idle=true broadcast is a no-op.
        val dupIdle = policy.onDeviceIdleChanged(nowIdle = true, nowElapsedMs = 15_000L, coreReady = true)
        check(!dupIdle.enteredDoze && !dupIdle.exitedDoze && !dupIdle.triggerNetworkRecovery, "duplicate idle broadcast is ignored")

        // Exiting Doze with core ready triggers network recovery.
        val exited = policy.onDeviceIdleChanged(nowIdle = false, nowElapsedMs = 20_000L, coreReady = true)
        check(!exited.enteredDoze && exited.exitedDoze && exited.triggerNetworkRecovery, "exiting Doze triggers /network/changed recovery")
        check(!policy.isIdle() && policy.shouldRotateLog() && policy.logRotateWaitMs() == DozePolicy.LOG_ROTATE_ACTIVE_MS, "exiting Doze restores active wait")

        // Rapid flap within debounce window suppresses duplicate recovery.
        policy.onDeviceIdleChanged(nowIdle = true, nowElapsedMs = 20_500L, coreReady = true)
        val flapExit = policy.onDeviceIdleChanged(nowIdle = false, nowElapsedMs = 21_000L, coreReady = true)
        check(flapExit.exitedDoze && !flapExit.triggerNetworkRecovery, "rapid exit within debounce suppresses duplicate recovery")

        // Exiting Doze when core is not ready does NOT trigger recovery.
        policy.onDeviceIdleChanged(nowIdle = true, nowElapsedMs = 25_000L, coreReady = false)
        val notReadyExit = policy.onDeviceIdleChanged(nowIdle = false, nowElapsedMs = 30_000L, coreReady = false)
        check(notReadyExit.exitedDoze && !notReadyExit.triggerNetworkRecovery, "exit with core not ready skips recovery")
    }

    private fun geoDownloadStateTests() {
        val connecting = GeoDownloadState.parseDownloadLine(
            "2026-12-28T00:00:00Z  INFO calibox::upgrade: downloading a missing database file=\"geosite.dat\" received=0 total=0"
        )
        check(
            connecting == GeoDownloadState.Record("geosite.dat", 0L, 0L),
            "parse connecting geosite.dat line"
        )
        check(
            GeoDownloadState.formatDetail(0L, 0L, { "${it}B" }, "Connecting…") == "Connecting…",
            "received=0 displays connecting hint"
        )
        check(
            GeoDownloadState.formatDetail(5_000_000L, 10_000_000L, { "${it / 1_000_000}MB" }, "Connecting…") == "5MB / 10MB (50%)",
            "determinate download displays bytes and percentage"
        )
        check(
            GeoDownloadState.formatDetail(2_000_000L, 0L, { "${it / 1_000_000}MB" }, "Connecting…") == "2MB",
            "unknown total displays received bytes without percentage"
        )
        check(
            GeoDownloadState.parseInstalledLine(
                "2026-12-28T00:00:04Z INFO calibox::upgrade: database installed file=\"geosite.dat\""
            ) == "geosite.dat",
            "parse database installed line"
        )

        // Daemon JSON status parsing
        val parsedDaemon = GeoDownloadState.parseDaemonStatus(
            """{"running":true,"core_running":false,"core_pid":0,"preparing":true,"geo_download":{"file":"geoip.dat","received":1048576,"total":4194304}}"""
        )
        check(
            parsedDaemon.preparing && parsedDaemon.download == GeoDownloadState.Record("geoip.dat", 1048576L, 4194304L),
            "parse caliboxd status geo_download payload"
        )
        val idleDaemon = GeoDownloadState.parseDaemonStatus("""{"running":true,"core_running":true,"core_pid":888,"preparing":false}""")
        check(!idleDaemon.preparing && idleDaemon.download == null, "idle caliboxd status has no geo_download")

        // Cross-process snapshot write/read/TTL expiry & incremental log tail scan
        val tmp = Files.createTempDirectory("calibox-geo-state-").toFile()
        try {
            val snap = File(tmp, "geo_download.json")
            val rec = GeoDownloadState.Record("geosite.dat", 2048L, 8192L)
            GeoDownloadState.writeSnapshot(snap, rec, nowMs = 10_000L)
            check(GeoDownloadState.readSnapshot(snap, nowMs = 50_000L) == rec, "fresh snapshot restores active download")
            check(GeoDownloadState.readSnapshot(snap, nowMs = 150_000L) == null, "expired snapshot is ignored and cleaned up")
            check(!snap.exists(), "expired snapshot file deleted")

            val log = File(tmp, "calibox.log").apply { writeText("boot\n") }
            var offset = log.length()
            log.appendText("2026-12-28T00:00:01Z INFO calibox::upgrade: downloading a missing database file=\"geosite.dat\" received=1024")
            val partialScan = GeoDownloadState.scanLogTail(log, offset)
            check(!partialScan.hasUpdate && partialScan.nextOffset == offset, "partial line waits for newline")

            log.appendText(" total=2048\n")
            val dlScan = GeoDownloadState.scanLogTail(log, offset)
            offset = dlScan.nextOffset
            check(
                dlScan.hasUpdate && dlScan.sawActivity && dlScan.latest == GeoDownloadState.Record("geosite.dat", 1024L, 2048L),
                "completed line emits download record"
            )

            log.appendText("2026-12-28T00:00:02Z INFO calibox::upgrade: database installed file=\"geosite.dat\"\n")
            val doneScan = GeoDownloadState.scanLogTail(log, offset)
            check(doneScan.hasUpdate && doneScan.sawActivity && doneScan.latest == null, "installed line clears active download")
        } finally {
            tmp.deleteRecursively()
        }
    }
}
