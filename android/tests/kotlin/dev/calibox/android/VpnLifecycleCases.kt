package dev.calibox.android

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object VpnLifecycleCases {
    private fun assertTrue(value: Boolean) = check(value)
    private fun assertFalse(value: Boolean) = check(!value)
    private fun assertNull(value: Any?) = check(value == null)
    private fun assertEquals(expected: Any?, actual: Any?) = check(expected == actual) {
        "Expected $expected, got $actual"
    }


    fun broadcastAutoStartRequiresOptInConsentAndDesiredState() {
        assertEquals(
            VpnLifecyclePolicy.BroadcastAction.START_VPN,
            VpnLifecyclePolicy.decideBroadcastAutoStart(
                action = VpnLifecyclePolicy.ACTION_BOOT_COMPLETED,
                vpnMode = true,
                bootStartEnabled = true,
                desiredRunning = true,
                vpnPermissionGranted = true,
                profileReady = true,
                alreadyRunningWithTun = false
            )
        )
        assertEquals(
            VpnLifecyclePolicy.BroadcastAction.START_VPN,
            VpnLifecyclePolicy.decideBroadcastAutoStart(
                action = VpnLifecyclePolicy.ACTION_MY_PACKAGE_REPLACED,
                vpnMode = true,
                bootStartEnabled = true,
                desiredRunning = true,
                vpnPermissionGranted = true,
                profileReady = true,
                alreadyRunningWithTun = false
            )
        )
        assertEquals(
            VpnLifecyclePolicy.BroadcastAction.IGNORE,
            VpnLifecyclePolicy.decideBroadcastAutoStart(
                action = VpnLifecyclePolicy.ACTION_BOOT_COMPLETED,
                vpnMode = true,
                bootStartEnabled = false,
                desiredRunning = true,
                vpnPermissionGranted = true,
                profileReady = true,
                alreadyRunningWithTun = false
            )
        )
        assertEquals(
            VpnLifecyclePolicy.BroadcastAction.IGNORE,
            VpnLifecyclePolicy.decideBroadcastAutoStart(
                action = VpnLifecyclePolicy.ACTION_BOOT_COMPLETED,
                vpnMode = true,
                bootStartEnabled = true,
                desiredRunning = false,
                vpnPermissionGranted = true,
                profileReady = true,
                alreadyRunningWithTun = false
            )
        )
        assertEquals(
            VpnLifecyclePolicy.BroadcastAction.CLEAR_DESIRED_AND_IGNORE,
            VpnLifecyclePolicy.decideBroadcastAutoStart(
                action = VpnLifecyclePolicy.ACTION_MY_PACKAGE_REPLACED,
                vpnMode = true,
                bootStartEnabled = true,
                desiredRunning = true,
                vpnPermissionGranted = false,
                profileReady = true,
                alreadyRunningWithTun = false
            )
        )
        assertEquals(
            VpnLifecyclePolicy.BroadcastAction.IGNORE,
            VpnLifecyclePolicy.decideBroadcastAutoStart(
                action = VpnLifecyclePolicy.ACTION_BOOT_COMPLETED,
                vpnMode = false,
                bootStartEnabled = true,
                desiredRunning = true,
                vpnPermissionGranted = true,
                profileReady = true,
                alreadyRunningWithTun = false
            )
        )
        assertEquals(
            VpnLifecyclePolicy.BroadcastAction.IGNORE,
            VpnLifecyclePolicy.decideBroadcastAutoStart(
                action = "android.intent.action.USER_PRESENT",
                vpnMode = true,
                bootStartEnabled = true,
                desiredRunning = true,
                vpnPermissionGranted = true,
                profileReady = true,
                alreadyRunningWithTun = false
            )
        )
    }

    fun startCommandSupportsAlwaysOnAndStickyRecoveryWithGuards() {
        for (action in listOf(VpnLifecyclePolicy.ACTION_RESTORE, VpnLifecyclePolicy.ACTION_VPN_SERVICE_INTERFACE)) {
            val stopped = VpnLifecyclePolicy.decideStartCommand(action, true, true, true, false, true, false, false)
            assertEquals(VpnLifecyclePolicy.ServiceAction.STOP_SERVICE, stopped.action)
            val root = VpnLifecyclePolicy.decideStartCommand(action, true, true, false, true, true, false, false)
            assertEquals(VpnLifecyclePolicy.ServiceAction.STOP_SERVICE, root.action)
        }
        val unflagged = VpnLifecyclePolicy.decideStartCommand(null, true, true, true, null, true, false, false)
        assertTrue(unflagged.sticky)
        assertEquals(true, unflagged.desiredStateUpdate)
        val standby = VpnLifecyclePolicy.decideStartCommand(
            VpnLifecyclePolicy.ACTION_STANDBY, true, false, true, null, false, false, false
        )
        assertNull(standby.desiredStateUpdate)
        assertEquals(false, standby.tunWanted)
        val racing = VpnLifecyclePolicy.decideStartCommand(
            VpnLifecyclePolicy.ACTION_STANDBY, true, false, true, true, true, true, true
        )
        assertTrue(racing.sticky)
        assertEquals(true, racing.tunWanted)
        val restored = VpnLifecyclePolicy.decideStartCommand(
            VpnLifecyclePolicy.ACTION_RESTORE, true, true, true, true, true, false, false
        )
        assertTrue(restored.sticky)
        assertNull(restored.desiredStateUpdate)
        val alwaysOn = VpnLifecyclePolicy.decideStartCommand(
            action = VpnLifecyclePolicy.ACTION_VPN_SERVICE_INTERFACE,
            hasIntent = true,
            extraTun = true,
            vpnMode = true,
            desiredRunning = null,
            vpnPermissionGranted = true,
            currentlyRunning = false,
            currentlyTunWanted = false
        )
        assertEquals(VpnLifecyclePolicy.ServiceAction.START_OR_SWITCH_TUN, alwaysOn.action)
        assertEquals(true, alwaysOn.tunWanted)
        assertEquals(true, alwaysOn.desiredStateUpdate)
        assertTrue(alwaysOn.sticky)

        val recover = VpnLifecyclePolicy.decideStartCommand(
            action = null,
            hasIntent = false,
            extraTun = true,
            vpnMode = true,
            desiredRunning = true,
            vpnPermissionGranted = true,
            currentlyRunning = false,
            currentlyTunWanted = false
        )
        assertEquals(VpnLifecyclePolicy.ServiceAction.START_OR_SWITCH_TUN, recover.action)
        assertEquals(true, recover.tunWanted)
        assertNull(recover.desiredStateUpdate)
        assertTrue(recover.sticky)

        val afterManualStop = VpnLifecyclePolicy.decideStartCommand(
            action = null,
            hasIntent = false,
            extraTun = true,
            vpnMode = true,
            desiredRunning = false,
            vpnPermissionGranted = true,
            currentlyRunning = false,
            currentlyTunWanted = false
        )
        assertEquals(VpnLifecyclePolicy.ServiceAction.STOP_SERVICE, afterManualStop.action)
        assertFalse(afterManualStop.sticky)

        val afterRevoke = VpnLifecyclePolicy.decideStartCommand(
            action = null,
            hasIntent = false,
            extraTun = true,
            vpnMode = true,
            desiredRunning = true,
            vpnPermissionGranted = false,
            currentlyRunning = false,
            currentlyTunWanted = false
        )
        assertEquals(VpnLifecyclePolicy.ServiceAction.STOP_SERVICE, afterRevoke.action)
        assertEquals(false, afterRevoke.desiredStateUpdate)
        assertFalse(afterRevoke.sticky)

        val disableTun = VpnLifecyclePolicy.decideStartCommand(
            action = VpnLifecyclePolicy.ACTION_START,
            hasIntent = true,
            extraTun = false,
            vpnMode = true,
            desiredRunning = true,
            vpnPermissionGranted = true,
            currentlyRunning = true,
            currentlyTunWanted = true
        )
        assertEquals(VpnLifecyclePolicy.ServiceAction.START_OR_SWITCH_TUN, disableTun.action)
        assertEquals(false, disableTun.tunWanted)
        assertEquals(false, disableTun.desiredStateUpdate)
        assertFalse(disableTun.sticky)

        val stop = VpnLifecyclePolicy.decideStartCommand(
            action = VpnLifecyclePolicy.ACTION_STOP,
            hasIntent = true,
            extraTun = true,
            vpnMode = true,
            desiredRunning = true,
            vpnPermissionGranted = true,
            currentlyRunning = true,
            currentlyTunWanted = true
        )
        assertEquals(VpnLifecyclePolicy.ServiceAction.STOP_SERVICE, stop.action)
        assertEquals(false, stop.desiredStateUpdate)
        assertFalse(stop.sticky)

        val crashes = mutableListOf<Long>()
        for (i in 0 until 4) {
            assertFalse(
                VpnLifecyclePolicy.recordCrashAndTripCircuitBreaker(
                    crashes,
                    nowMs = 10_000L + i * 5_000L,
                    startedAtMs = 5_000L + i * 5_000L,
                    answered = true
                )
            )
        }
        assertTrue(
            VpnLifecyclePolicy.recordCrashAndTripCircuitBreaker(
                crashes,
                nowMs = 30_000L,
                startedAtMs = 25_000L,
                answered = true
            )
        )
    }

    fun underlyingNetworkTrackerIsolatesStandbyDebouncesOfflineAndNotifiesDefaultSwitchOnce() {
        val wifi = UnderlyingNetworkTracker.NetInfo(
            handle = 10L,
            validated = true,
            transportRank = UnderlyingNetworkTracker.TRANSPORT_WIFI
        )
        val cell = UnderlyingNetworkTracker.NetInfo(
            handle = 20L,
            validated = true,
            transportRank = UnderlyingNetworkTracker.TRANSPORT_CELLULAR
        )
        val cellUpdated = cell.copy(validated = false)

        val parallel = UnderlyingNetworkTracker(true)
        parallel.initialize()
        parallel.onPhysicalAvailable(wifi)
        parallel.onDefaultChanged(wifi)
        parallel.onPhysicalAvailable(cell)
        assertTrue(parallel.onDefaultChanged(cell).notifyCoreNetworkChanged)
        assertFalse(parallel.onDefaultLost(wifi.handle).notifyCoreNetworkChanged)
        assertFalse(parallel.onPhysicalLost(wifi.handle).notifyCoreNetworkChanged)
        assertFalse(parallel.onDefaultChanged(cellUpdated).notifyCoreNetworkChanged)

        val legacy = UnderlyingNetworkTracker(false)
        legacy.initialize()
        legacy.onDefaultChanged(cell)
        assertFalse(legacy.onPhysicalAvailable(wifi).notifyCoreNetworkChanged)
        assertTrue(legacy.onDefaultHidden().notifyCoreNetworkChanged)
        assertFalse(legacy.onDefaultChanged(wifi).notifyCoreNetworkChanged)

        for (useBestMatching in listOf(true, false)) {
            val tracker = UnderlyingNetworkTracker(useSystemBestMatching = useBestMatching)
            val init = tracker.initialize()
            assertTrue(init.scheduleOfflineDebounce)
            assertFalse(init.notifyCoreNetworkChanged)

            val firstNet = if (useBestMatching) tracker.onDefaultChanged(wifi) else tracker.onPhysicalAvailable(wifi)
            assertTrue(firstNet.cancelOfflineDebounce)
            assertTrue(firstNet.underlyingChanged)
            assertEquals(UnderlyingNetworkTracker.UnderlyingTarget.Explicit(10L), firstNet.underlyingTarget)
            assertFalse(firstNet.notifyCoreNetworkChanged)

            val cellUp = tracker.onPhysicalAvailable(cell)
            assertFalse(cellUp.notifyCoreNetworkChanged)
            assertFalse(cellUp.underlyingChanged)
            val cellChange = tracker.onPhysicalAvailable(cellUpdated)
            assertFalse(cellChange.notifyCoreNetworkChanged)
            assertFalse(cellChange.underlyingChanged)
            val cellDown = tracker.onPhysicalLost(cell.handle)
            assertFalse(cellDown.notifyCoreNetworkChanged)
            assertFalse(cellDown.underlyingChanged)

            assertFalse(tracker.onPhysicalAvailable(cellUpdated).notifyCoreNetworkChanged)
            var notifyCount = 0
            val wifiLost = tracker.onPhysicalLost(wifi.handle)
            if (wifiLost.notifyCoreNetworkChanged) notifyCount++
            if (useBestMatching) {
                val defaultLost = tracker.onDefaultLost(wifi.handle)
                if (defaultLost.notifyCoreNetworkChanged) notifyCount++
                val defaultCell = tracker.onDefaultChanged(cellUpdated)
                if (defaultCell.notifyCoreNetworkChanged) notifyCount++
                val dupCell = tracker.onDefaultChanged(cell)
                if (dupCell.notifyCoreNetworkChanged) notifyCount++
            }
            assertEquals(1, notifyCount)
            assertEquals(UnderlyingNetworkTracker.UnderlyingTarget.Explicit(20L), tracker.currentTarget())

            val allLost = tracker.onPhysicalLost(cell.handle)
            if (useBestMatching) tracker.onDefaultLost(cell.handle)
            assertTrue(allLost.scheduleOfflineDebounce)
            assertFalse(allLost.underlyingChanged)
            assertEquals(UnderlyingNetworkTracker.UnderlyingTarget.Explicit(20L), tracker.currentTarget())

            val wifiBack = if (useBestMatching) tracker.onDefaultChanged(wifi) else tracker.onPhysicalAvailable(wifi)
            assertTrue(wifiBack.cancelOfflineDebounce)
            assertEquals(UnderlyingNetworkTracker.UnderlyingTarget.Explicit(10L), wifiBack.underlyingTarget)
            assertTrue(wifiBack.notifyCoreNetworkChanged)
            assertFalse(tracker.onOfflineDebounceFired().underlyingChanged)

            val lostAgain = tracker.onPhysicalLost(wifi.handle)
            if (useBestMatching) tracker.onDefaultLost(wifi.handle)
            assertTrue(lostAgain.scheduleOfflineDebounce)
            val offline = tracker.onOfflineDebounceFired()
            assertTrue(offline.underlyingChanged)
            assertEquals(UnderlyingNetworkTracker.UnderlyingTarget.Offline, offline.underlyingTarget)

            val onlineAgain = if (useBestMatching) tracker.onDefaultChanged(wifi) else tracker.onPhysicalAvailable(wifi)
            assertTrue(onlineAgain.underlyingChanged)
            assertEquals(UnderlyingNetworkTracker.UnderlyingTarget.Explicit(10L), onlineAgain.underlyingTarget)
            assertTrue(onlineAgain.notifyCoreNetworkChanged)
        }
    }

    fun socketProtectRetryOffloadsTransientFailuresWithoutBlockingFastPath() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val rejectAll = Executor { throw RejectedExecutionException("fast path must not submit") }
            val fast = SocketProtectRetry.dispatch(
                vpnUp = { true },
                isClosed = { false },
                protect = { true },
                retryExecutor = rejectAll,
                onRetryComplete = { throw AssertionError("unexpected retry callback") }
            )
            assertEquals(SocketProtectRetry.DispatchResult.IMMEDIATE_SUCCESS, fast)

            val slowEntered = CountDownLatch(1)
            val releaseSlow = CountDownLatch(1)
            val slowDone = CountDownLatch(1)
            val slowResult = AtomicBoolean(false)
            val attempts = AtomicInteger(0)

            val offloaded = SocketProtectRetry.dispatch(
                vpnUp = { true },
                isClosed = { false },
                protect = {
                    val n = attempts.incrementAndGet()
                    if (n == 2) {
                        slowEntered.countDown()
                        releaseSlow.await(2, TimeUnit.SECONDS)
                    }
                    n >= 3
                },
                retryExecutor = pool,
                onRetryComplete = { ok ->
                    slowResult.set(ok)
                    slowDone.countDown()
                },
                sleep = { /* no wall-clock sleep needed */ },
                delaysMs = longArrayOf(10L, 20L, 30L)
            )
            assertEquals(SocketProtectRetry.DispatchResult.OFFLOADED_FOR_RETRY, offloaded)
            assertTrue(slowEntered.await(2, TimeUnit.SECONDS))

            val second = SocketProtectRetry.dispatch(
                vpnUp = { true },
                isClosed = { false },
                protect = { true },
                retryExecutor = pool,
                onRetryComplete = { throw AssertionError("fast request #2 must not offload") }
            )
            assertEquals(SocketProtectRetry.DispatchResult.IMMEDIATE_SUCCESS, second)

            releaseSlow.countDown()
            assertTrue(slowDone.await(2, TimeUnit.SECONDS))
            assertTrue(slowResult.get())
            assertEquals(3, attempts.get())

            var calls = 0
            var recovered = false
            SocketProtectRetry.dispatch({ true }, { false }, {
                if (++calls < 3) throw IllegalStateException()
                true
            }, Executor { it.run() }, { recovered = it }, sleep = {})
            assertTrue(recovered)

            val slept = mutableListOf<Long>()
            val persistent = SocketProtectRetry.protectAfterFirstFailure(
                vpnUp = { true },
                isClosed = { false },
                protect = { false },
                sleep = { slept.add(it) },
                delaysMs = longArrayOf(20L, 40L, 60L)
            )
            assertFalse(persistent)
            assertEquals(listOf(20L, 40L, 60L), slept)

            assertFalse(
                SocketProtectRetry.protectAfterFirstFailure(
                    vpnUp = { false },
                    isClosed = { false },
                    protect = { throw AssertionError("should not protect when VPN is down") },
                    sleep = { throw AssertionError("should not sleep when VPN is down") }
                )
            )
            assertFalse(
                SocketProtectRetry.protectAfterFirstFailure(
                    vpnUp = { true },
                    isClosed = { true },
                    protect = { throw AssertionError("should not protect when closed") },
                    sleep = { throw AssertionError("should not sleep when closed") }
                )
            )

            val rejected = SocketProtectRetry.dispatch(
                vpnUp = { true },
                isClosed = { false },
                protect = { false },
                retryExecutor = rejectAll,
                onRetryComplete = { throw AssertionError("rejected task must not invoke callback") }
            )
            assertEquals(SocketProtectRetry.DispatchResult.IMMEDIATE_FAILURE, rejected)
        } finally {
            pool.shutdownNow()
        }
    }

    fun tilePolicyRefreshesOnlyOnDiscreteStateChangeAndUnlocksWhenLocked() {
        val enabled = TileStatePolicy.Snapshot(
            serviceRunning = true,
            vpnMode = true,
            tunEnabled = true,
            phaseId = 1,
            pending = false
        )
        assertTrue(TileStatePolicy.shouldRefresh(null, enabled))
        assertFalse(TileStatePolicy.shouldRefresh(enabled, enabled.copy()))

        val disabling = enabled.copy(phaseId = 2, pending = true)
        assertTrue(TileStatePolicy.shouldRefresh(enabled, disabling))
        val disabled = enabled.copy(tunEnabled = false, phaseId = 3, pending = false)
        assertTrue(TileStatePolicy.shouldRefresh(disabling, disabled))
        val stopped = disabled.copy(serviceRunning = false, tunEnabled = null, phaseId = 4)
        assertTrue(TileStatePolicy.shouldRefresh(disabled, stopped))

        assertEquals(TileStatePolicy.ClickAction.UNLOCK_AND_RUN, TileStatePolicy.clickAction(isLocked = true))
        assertEquals(TileStatePolicy.ClickAction.RUN_IMMEDIATELY, TileStatePolicy.clickAction(isLocked = false))

        assertEquals(TileStatePolicy.VisualState.ACTIVE, TileStatePolicy.visualState(true, true, true, false))
        assertEquals(TileStatePolicy.VisualState.INACTIVE, TileStatePolicy.visualState(true, true, false, false))
        assertEquals(TileStatePolicy.VisualState.UNAVAILABLE, TileStatePolicy.visualState(true, true, true, true))
        assertEquals(TileStatePolicy.VisualState.INACTIVE, TileStatePolicy.visualState(false, true, null, false))
        assertEquals(TileStatePolicy.VisualState.UNAVAILABLE, TileStatePolicy.visualState(false, false, null, false))
    }
}
