package id.privagecko.browser.adblock

class AdBlockStatsTracker {
    private val lock = Any()
    private var current = StatsUpdate(blockedCount = 0, topDomains = emptyList())

    fun reset() {
        synchronized(lock) {
            current = StatsUpdate(blockedCount = 0, topDomains = emptyList())
        }
    }

    fun applyFromExtension(update: StatsUpdate) {
        synchronized(lock) {
            current = StatsUpdate(
                blockedCount = update.blockedCount.coerceAtLeast(0),
                topDomains = update.topDomains.toList()
            )
        }
    }

    fun snapshot(): StatsUpdate {
        synchronized(lock) {
            return current
        }
    }
}
