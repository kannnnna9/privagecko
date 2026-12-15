package id.privagecko.browser.session

/**
 * Keeps a lightweight private GeckoSession alive while the user is actively browsing so
 * OS termination (`onKill`) of the foreground content tab does not drop Gecko's active private
 * browsing context count from `1 -> 0` and trigger `last-pb-context-exited` before tab recovery.
 *
 * The anchor is only created/renewed from foreground transitions (`ScreenMode.BROWSING`) and is
 * released whenever returning to `ScreenMode.HOME`, resetting the session, or exiting the app.
 */
class PrivateContextAnchorCoordinator<T : Any>(
    private val createAndOpenAnchor: () -> T,
    private val isAnchorOpen: (T) -> Boolean,
    private val reinforceAnchorPriority: (T) -> Unit,
    private val closeAnchor: (T) -> Unit
) {
    var anchor: T? = null
        private set

    fun syncForScreenMode(screenMode: ScreenMode): T? {
        if (screenMode == ScreenMode.HOME) {
            release()
            return null
        }

        val existing = anchor
        if (existing != null) {
            if (isAnchorOpen(existing)) {
                reinforceAnchorPriority(existing)
                return existing
            }
            release()
        }

        val created = createAndOpenAnchor()
        anchor = created
        reinforceAnchorPriority(created)
        return created
    }

    fun reinforceIfOpen() {
        val existing = anchor ?: return
        if (isAnchorOpen(existing)) {
            reinforceAnchorPriority(existing)
        } else {
            anchor = null
            closeAnchor(existing)
        }
    }

    fun onAnchorInterrupted(interrupted: T): Boolean {
        val existing = anchor ?: return false
        if (existing !== interrupted) return false
        anchor = null
        closeAnchor(existing)
        return true
    }

    fun release() {
        val existing = anchor ?: return
        anchor = null
        closeAnchor(existing)
    }
}
