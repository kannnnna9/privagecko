package id.privagecko.browser.session

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionRecoveryPolicyTest {

    @Test
    fun killsWithinWindowRestoreStateUpToBudgetThenFallbackToHome() {
        val policy = SessionRecoveryPolicy(
            windowMillis = 20_000L,
            maxKillRecoveriesInWindow = 3,
            maxCrashRecoveriesInWindow = 1
        )

        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = true),
            policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 1_000L)
        )
        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = true),
            policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 5_000L)
        )
        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = true),
            policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 12_000L)
        )
        assertEquals(
            RecoveryDecision.FallbackToHome,
            policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 15_000L)
        )
    }

    @Test
    fun killsAfterWindowElapsesExpireOldTimestampsAndAllowRecoveryAgain() {
        val policy = SessionRecoveryPolicy(
            windowMillis = 20_000L,
            maxKillRecoveriesInWindow = 3,
            maxCrashRecoveriesInWindow = 1
        )

        policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 1_000L)
        policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 2_000L)
        policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 3_000L)

        // 1_000L is > 20_000L old at 22_000L, freeing budget
        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = true),
            policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 22_000L)
        )
    }

    @Test
    fun crashesAllowOneReloadPerWindowThenFallbackAndRecoverAfterWindow() {
        val policy = SessionRecoveryPolicy(
            windowMillis = 20_000L,
            maxKillRecoveriesInWindow = 3,
            maxCrashRecoveriesInWindow = 1
        )

        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = false),
            policy.decide(SessionInterruptionKind.CRASHED, hasRecoverablePage = true, nowMillis = 1_000L)
        )
        assertEquals(
            RecoveryDecision.FallbackToHome,
            policy.decide(SessionInterruptionKind.CRASHED, hasRecoverablePage = true, nowMillis = 10_000L)
        )

        // After full window passes from the original 1_000L timestamp, recovery is allowed again
        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = false),
            policy.decide(SessionInterruptionKind.CRASHED, hasRecoverablePage = true, nowMillis = 22_000L)
        )
    }

    @Test
    fun nonRecoverablePageReturnsFallbackWithoutConsumingBudget() {
        val policy = SessionRecoveryPolicy(
            windowMillis = 20_000L,
            maxKillRecoveriesInWindow = 1,
            maxCrashRecoveriesInWindow = 1
        )

        assertEquals(
            RecoveryDecision.FallbackToHome,
            policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = false, nowMillis = 1_000L)
        )
        assertEquals(
            RecoveryDecision.FallbackToHome,
            policy.decide(SessionInterruptionKind.CRASHED, hasRecoverablePage = false, nowMillis = 2_000L)
        )

        // Budget must still be available when a recoverable page is interrupted
        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = true),
            policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 3_000L)
        )
        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = false),
            policy.decide(SessionInterruptionKind.CRASHED, hasRecoverablePage = true, nowMillis = 4_000L)
        )
    }

    @Test
    fun resetClearsKillAndCrashBudgets() {
        val policy = SessionRecoveryPolicy(
            windowMillis = 20_000L,
            maxKillRecoveriesInWindow = 1,
            maxCrashRecoveriesInWindow = 1
        )

        policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 1_000L)
        policy.decide(SessionInterruptionKind.CRASHED, hasRecoverablePage = true, nowMillis = 1_000L)

        policy.reset()

        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = true),
            policy.decide(SessionInterruptionKind.KILLED, hasRecoverablePage = true, nowMillis = 2_000L)
        )
        assertEquals(
            RecoveryDecision.RestoreOrReload(preferStateRestore = false),
            policy.decide(SessionInterruptionKind.CRASHED, hasRecoverablePage = true, nowMillis = 2_000L)
        )
    }
}
