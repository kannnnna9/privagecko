package id.privagecko.browser.session

import id.privagecko.browser.adblock.AdBlockStatsTracker
import id.privagecko.browser.adblock.FilterMetadata
import id.privagecko.browser.adblock.StatsUpdate
import id.privagecko.browser.adblock.UpdateResult
import id.privagecko.browser.navigation.UrlResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class BrowserController(initialFilterMetadata: FilterMetadata) {
    private val lock = Any()
    private val statsTracker = AdBlockStatsTracker()
    private val _state = MutableStateFlow(BrowserUiState(filterMetadata = initialFilterMetadata))
    val state: StateFlow<BrowserUiState> = _state.asStateFlow()

    fun onSubmitInput(raw: String): String? {
        if (raw.isBlank()) return null
        val resolved = UrlResolver.resolveInput(raw)
        if (resolved.isBlank()) return null

        synchronized(lock) {
            statsTracker.reset()
            val snapshot = statsTracker.snapshot()
            _state.value = _state.value.copy(
                screenMode = ScreenMode.BROWSING,
                currentUrl = resolved,
                displayHost = UrlResolver.displayHost(resolved),
                isSecure = false,
                isLoading = true,
                progress = 0,
                isAdBlockPanelOpen = false,
                blockedCount = snapshot.blockedCount,
                topBlockedDomains = snapshot.topDomains
            )
        }
        return resolved
    }

    fun onPageStart(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || isAboutBlank(trimmed)) return

        synchronized(lock) {
            statsTracker.reset()
            val snapshot = statsTracker.snapshot()
            _state.value = _state.value.copy(
                screenMode = ScreenMode.BROWSING,
                currentUrl = trimmed,
                displayHost = UrlResolver.displayHost(trimmed),
                isSecure = false,
                isLoading = true,
                progress = 0,
                blockedCount = snapshot.blockedCount,
                topBlockedDomains = snapshot.topDomains
            )
        }
    }

    fun onProgress(progress: Int) {
        val clamped = progress.coerceIn(0, 100)
        synchronized(lock) {
            if (_state.value.screenMode == ScreenMode.HOME) return
            _state.value = _state.value.copy(progress = clamped)
        }
    }

    fun onPageStop(success: Boolean) {
        synchronized(lock) {
            if (_state.value.screenMode == ScreenMode.HOME) return
            _state.value = _state.value.copy(
                isLoading = false,
                progress = if (success) 100 else 0
            )
        }
    }

    fun onLocationChange(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return

        synchronized(lock) {
            if (_state.value.screenMode == ScreenMode.HOME || isAboutBlank(trimmed)) return
            _state.value = _state.value.copy(
                currentUrl = trimmed,
                displayHost = UrlResolver.displayHost(trimmed)
            )
        }
    }

    fun onSecurityChange(isSecure: Boolean) {
        synchronized(lock) {
            if (_state.value.screenMode == ScreenMode.HOME) return
            _state.value = _state.value.copy(isSecure = isSecure)
        }
    }

    fun onHistoryChange(canGoBack: Boolean, canGoForward: Boolean) {
        synchronized(lock) {
            if (_state.value.screenMode == ScreenMode.HOME) return
            _state.value = _state.value.copy(
                canGoBack = canGoBack,
                canGoForward = canGoForward
            )
        }
    }

    fun onStatsUpdate(stats: StatsUpdate) {
        synchronized(lock) {
            if (_state.value.screenMode == ScreenMode.HOME) return
            statsTracker.applyFromExtension(stats)
            val snapshot = statsTracker.snapshot()
            _state.value = _state.value.copy(
                blockedCount = snapshot.blockedCount,
                topBlockedDomains = snapshot.topDomains
            )
        }
    }

    fun toggleAdBlock(): Boolean {
        synchronized(lock) {
            val nextEnabled = !_state.value.isAdBlockEnabled
            _state.value = _state.value.copy(isAdBlockEnabled = nextEnabled)
            return nextEnabled
        }
    }

    fun toggleAdBlockPanel() {
        synchronized(lock) {
            _state.value = _state.value.copy(
                isAdBlockPanelOpen = !_state.value.isAdBlockPanelOpen
            )
        }
    }

    fun closeAdBlockPanelIfOpen(): Boolean {
        synchronized(lock) {
            if (!_state.value.isAdBlockPanelOpen) return false
            _state.value = _state.value.copy(isAdBlockPanelOpen = false)
            return true
        }
    }

    fun onStartFilterUpdate() {
        synchronized(lock) {
            _state.value = _state.value.copy(
                isUpdatingFilters = true,
                filterUpdateMessage = null
            )
        }
    }

    fun onFinishFilterUpdate(result: UpdateResult) {
        synchronized(lock) {
            _state.value = when (result) {
                is UpdateResult.Success -> _state.value.copy(
                    isUpdatingFilters = false,
                    filterMetadata = result.metadata,
                    filterUpdateMessage = "Filter diperbarui (${result.metadata.domainCount} domain)"
                )
                is UpdateResult.Failure -> _state.value.copy(
                    isUpdatingFilters = false,
                    filterUpdateMessage = result.userMessage
                )
            }
        }
    }

    fun onBackPressedOnWeb(canWebGoBack: Boolean): BackOutcome {
        synchronized(lock) {
            val current = _state.value
            return when {
                current.isAdBlockPanelOpen -> {
                    _state.value = current.copy(isAdBlockPanelOpen = false)
                    BackOutcome.CLOSE_PANEL
                }
                current.screenMode == ScreenMode.HOME -> BackOutcome.EXIT_APP
                canWebGoBack -> BackOutcome.WEB_GO_BACK
                else -> {
                    statsTracker.reset()
                    val snapshot = statsTracker.snapshot()
                    _state.value = current.copy(
                        screenMode = ScreenMode.HOME,
                        currentUrl = "",
                        displayHost = "",
                        isSecure = false,
                        isLoading = false,
                        progress = 0,
                        canGoBack = false,
                        canGoForward = false,
                        blockedCount = snapshot.blockedCount,
                        topBlockedDomains = snapshot.topDomains
                    )
                    BackOutcome.RETURN_HOME
                }
            }
        }
    }

    fun onResetSession() {
        synchronized(lock) {
            statsTracker.reset()
            val snapshot = statsTracker.snapshot()
            _state.value = _state.value.copy(
                screenMode = ScreenMode.HOME,
                currentUrl = "",
                displayHost = "",
                isSecure = false,
                isLoading = false,
                progress = 0,
                canGoBack = false,
                canGoForward = false,
                isAdBlockPanelOpen = false,
                blockedCount = snapshot.blockedCount,
                topBlockedDomains = snapshot.topDomains,
                toastMessage = TOAST_SESSION_CLEARED
            )
        }
    }

    fun onSessionRecovering() {
        synchronized(lock) {
            val current = _state.value
            if (current.screenMode != ScreenMode.BROWSING) return
            statsTracker.reset()
            val snapshot = statsTracker.snapshot()
            _state.value = current.copy(
                screenMode = ScreenMode.BROWSING,
                isLoading = true,
                progress = 0,
                blockedCount = snapshot.blockedCount,
                topBlockedDomains = snapshot.topDomains
            )
        }
    }

    fun consumeToast(): String? {
        synchronized(lock) {
            val current = _state.value
            val message = current.toastMessage ?: return null
            _state.value = current.copy(toastMessage = null)
            return message
        }
    }

    private fun isAboutBlank(url: String): Boolean {
        return url.equals("about:blank", ignoreCase = true) ||
            url.regionMatches(0, "about:blank#", 0, "about:blank#".length, ignoreCase = true)
    }

    companion object {
        const val TOAST_SESSION_CLEARED = "Sesi, cookie & histori terhapus"
    }
}
