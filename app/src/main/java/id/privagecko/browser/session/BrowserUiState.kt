package id.privagecko.browser.session

import id.privagecko.browser.adblock.DomainCount
import id.privagecko.browser.adblock.FilterMetadata

enum class ScreenMode {
    HOME,
    BROWSING
}

enum class BackOutcome {
    CLOSE_PANEL,
    WEB_GO_BACK,
    RETURN_HOME,
    EXIT_APP
}

data class BrowserUiState(
    val screenMode: ScreenMode = ScreenMode.HOME,
    val currentUrl: String = "",
    val displayHost: String = "",
    val isSecure: Boolean = false,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isAdBlockEnabled: Boolean = true,
    val isAdBlockPanelOpen: Boolean = false,
    val blockedCount: Int = 0,
    val topBlockedDomains: List<DomainCount> = emptyList(),
    val filterMetadata: FilterMetadata,
    val isUpdatingFilters: Boolean = false,
    val filterUpdateMessage: String? = null,
    val toastMessage: String? = null
)
