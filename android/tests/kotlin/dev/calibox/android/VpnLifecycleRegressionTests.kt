package dev.calibox.android

object VpnLifecycleRegressionTests {
    fun runAll() {
        VpnLifecycleCases.broadcastAutoStartRequiresOptInConsentAndDesiredState()
        VpnLifecycleCases.startCommandSupportsAlwaysOnAndStickyRecoveryWithGuards()
        VpnLifecycleCases.underlyingNetworkTrackerIsolatesStandbyDebouncesOfflineAndNotifiesDefaultSwitchOnce()
        VpnLifecycleCases.socketProtectRetryOffloadsTransientFailuresWithoutBlockingFastPath()
        VpnLifecycleCases.tilePolicyRefreshesOnlyOnDiscreteStateChangeAndUnlocksWhenLocked()
        println("  vpn lifecycle: boot/upgrade auto-start, Always-On/START_STICKY, underlying networks, protect retry, tile policy")
    }
}
