package id.privagecko.browser.session

enum class SessionInterruptionKind {
    KILLED,
    CRASHED
}

sealed class RecoveryDecision {
    data class RestoreOrReload(val preferStateRestore: Boolean) : RecoveryDecision()
    data object FallbackToHome : RecoveryDecision()
}

class SessionRecoveryPolicy(
    private val windowMillis: Long = DEFAULT_WINDOW_MILLIS,
    private val maxKillRecoveriesInWindow: Int = DEFAULT_MAX_KILL_RECOVERIES,
    private val maxCrashRecoveriesInWindow: Int = DEFAULT_MAX_CRASH_RECOVERIES
) {
    private val recentKillTimes = ArrayDeque<Long>()
    private val recentCrashTimes = ArrayDeque<Long>()

    fun decide(
        kind: SessionInterruptionKind,
        hasRecoverablePage: Boolean,
        nowMillis: Long
    ): RecoveryDecision {
        if (!hasRecoverablePage) {
            return RecoveryDecision.FallbackToHome
        }
        return when (kind) {
            SessionInterruptionKind.KILLED -> {
                prune(recentKillTimes, nowMillis)
                if (recentKillTimes.size < maxKillRecoveriesInWindow) {
                    recentKillTimes.addLast(nowMillis)
                    RecoveryDecision.RestoreOrReload(preferStateRestore = true)
                } else {
                    recentKillTimes.clear()
                    RecoveryDecision.FallbackToHome
                }
            }
            SessionInterruptionKind.CRASHED -> {
                prune(recentCrashTimes, nowMillis)
                if (recentCrashTimes.size < maxCrashRecoveriesInWindow) {
                    recentCrashTimes.addLast(nowMillis)
                    RecoveryDecision.RestoreOrReload(preferStateRestore = false)
                } else {
                    recentCrashTimes.clear()
                    RecoveryDecision.FallbackToHome
                }
            }
        }
    }

    fun reset() {
        recentKillTimes.clear()
        recentCrashTimes.clear()
    }

    private fun prune(timestamps: ArrayDeque<Long>, nowMillis: Long) {
        if (timestamps.any { it > nowMillis }) {
            timestamps.clear()
            return
        }
        while (timestamps.isNotEmpty() && nowMillis - timestamps.first() > windowMillis) {
            timestamps.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_WINDOW_MILLIS = 20_000L
        const val DEFAULT_MAX_KILL_RECOVERIES = 3
        const val DEFAULT_MAX_CRASH_RECOVERIES = 1
    }
}
