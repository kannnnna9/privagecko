package id.privagecko.browser.session

import id.privagecko.browser.adblock.DomainCount
import id.privagecko.browser.adblock.FilterMetadata
import id.privagecko.browser.adblock.StatsUpdate
import id.privagecko.browser.adblock.UpdateResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserControllerTest {

    private fun bundledMetadata() = FilterMetadata(
        domainCount = 203290,
        allowCount = 11,
        updatedAtIso = "2026-12-13T10:53:44Z",
        sourceLabel = "Bawaan (AdGuard DNS + ABPindo)"
    )

    @Test
    fun resetSessionClearsUrlStatsAndReturnsHomeLeavingFilterMetadataIntact() {
        val controller = BrowserController(bundledMetadata())

        assertEquals(ScreenMode.HOME, controller.state.value.screenMode)
        assertEquals("https://contoh.id", controller.onSubmitInput("contoh.id"))
        controller.onPageStart("https://contoh.id")
        controller.onSecurityChange(true)
        controller.onHistoryChange(canGoBack = true, canGoForward = true)
        controller.onStatsUpdate(
            StatsUpdate(
                blockedCount = 12,
                topDomains = listOf(
                    DomainCount("doubleclick.net", 8),
                    DomainCount("iklan.id", 4)
                )
            )
        )
        assertEquals(12, controller.state.value.blockedCount)

        val updatedMetadata = FilterMetadata(
            domainCount = 205000,
            allowCount = 15,
            updatedAtIso = "2026-12-13T12:00:00Z",
            sourceLabel = "Online (AdGuard + ABPindo)"
        )
        controller.onStartFilterUpdate()
        assertTrue(controller.state.value.isUpdatingFilters)
        controller.onFinishFilterUpdate(UpdateResult.Success(updatedMetadata))

        controller.toggleAdBlockPanel()
        assertTrue(controller.state.value.isAdBlockPanelOpen)

        controller.onResetSession()

        val stateAfterReset = controller.state.value
        assertEquals(ScreenMode.HOME, stateAfterReset.screenMode)
        assertEquals("", stateAfterReset.currentUrl)
        assertEquals("", stateAfterReset.displayHost)
        assertFalse(stateAfterReset.isSecure)
        assertFalse(stateAfterReset.isLoading)
        assertEquals(0, stateAfterReset.progress)
        assertFalse(stateAfterReset.canGoBack)
        assertFalse(stateAfterReset.canGoForward)
        assertFalse(stateAfterReset.isAdBlockPanelOpen)
        assertEquals(0, stateAfterReset.blockedCount)
        assertEquals(emptyList<DomainCount>(), stateAfterReset.topBlockedDomains)
        assertEquals("Sesi, cookie & histori terhapus", stateAfterReset.toastMessage)
        assertEquals("Online (AdGuard + ABPindo)", stateAfterReset.filterMetadata.sourceLabel)
        assertEquals(205000, stateAfterReset.filterMetadata.domainCount)

        assertEquals("Sesi, cookie & histori terhapus", controller.consumeToast())
        assertNull(controller.consumeToast())
        assertNull(controller.state.value.toastMessage)
    }

    @Test
    fun handlesBackNavigationAcrossAllFourOutcomes() {
        val controller = BrowserController(bundledMetadata())

        // 1. HOME with panel closed -> EXIT_APP
        assertEquals(BackOutcome.EXIT_APP, controller.onBackPressedOnWeb(canWebGoBack = false))

        // 2. Panel open -> CLOSE_PANEL (works on HOME and BROWSING)
        controller.toggleAdBlockPanel()
        assertTrue(controller.state.value.isAdBlockPanelOpen)
        assertEquals(BackOutcome.CLOSE_PANEL, controller.onBackPressedOnWeb(canWebGoBack = false))
        assertFalse(controller.state.value.isAdBlockPanelOpen)
        assertEquals(ScreenMode.HOME, controller.state.value.screenMode)

        controller.onSubmitInput("contoh.id")
        controller.onPageStart("https://contoh.id")
        controller.onStatsUpdate(StatsUpdate(5, listOf(DomainCount("ads.id", 5))))
        controller.toggleAdBlockPanel()
        assertEquals(BackOutcome.CLOSE_PANEL, controller.onBackPressedOnWeb(canWebGoBack = true))
        assertFalse(controller.state.value.isAdBlockPanelOpen)
        assertEquals(ScreenMode.BROWSING, controller.state.value.screenMode)
        assertEquals(5, controller.state.value.blockedCount)

        // 3. BROWSING with web history -> WEB_GO_BACK
        assertEquals(BackOutcome.WEB_GO_BACK, controller.onBackPressedOnWeb(canWebGoBack = true))
        assertEquals(ScreenMode.BROWSING, controller.state.value.screenMode)

        // 4. BROWSING at root of tab history -> RETURN_HOME and clear state/stats
        controller.onSecurityChange(true)
        controller.onProgress(60)
        assertEquals(BackOutcome.RETURN_HOME, controller.onBackPressedOnWeb(canWebGoBack = false))
        val returned = controller.state.value
        assertEquals(ScreenMode.HOME, returned.screenMode)
        assertEquals("", returned.currentUrl)
        assertEquals("", returned.displayHost)
        assertFalse(returned.isSecure)
        assertFalse(returned.isLoading)
        assertEquals(0, returned.progress)
        assertEquals(0, returned.blockedCount)
        assertEquals(emptyList<DomainCount>(), returned.topBlockedDomains)
        assertNull(returned.toastMessage)
    }

    @Test
    fun resetsStatsOnNewPageAndIgnoresBlankOrHomeStats() {
        val controller = BrowserController(bundledMetadata())

        // Blank input does nothing
        assertNull(controller.onSubmitInput("   "))
        assertEquals(ScreenMode.HOME, controller.state.value.screenMode)

        // about:blank, stale location updates, and stray stats do not leave HOME or leak URL
        controller.onPageStart("about:blank")
        controller.onLocationChange("about:blank")
        controller.onLocationChange("https://stale-after-reset.example")
        controller.onStatsUpdate(StatsUpdate(3, listOf(DomainCount("ads.id", 3))))
        controller.onSecurityChange(true)
        controller.onHistoryChange(canGoBack = true, canGoForward = true)
        assertEquals(ScreenMode.HOME, controller.state.value.screenMode)
        assertEquals("", controller.state.value.currentUrl)
        assertEquals("", controller.state.value.displayHost)
        assertEquals(0, controller.state.value.blockedCount)
        assertFalse(controller.state.value.isSecure)
        assertFalse(controller.state.value.canGoBack)

        // Navigating between pages resets stats cleanly on each new page start
        controller.onPageStart("https://a.example")
        assertEquals(ScreenMode.BROWSING, controller.state.value.screenMode)
        controller.onStatsUpdate(StatsUpdate(7, listOf(DomainCount("tracker.net", 7))))
        assertEquals(7, controller.state.value.blockedCount)

        controller.onPageStart("https://b.example")
        assertEquals(0, controller.state.value.blockedCount)
        assertEquals(emptyList<DomainCount>(), controller.state.value.topBlockedDomains)
        assertEquals("b.example", controller.state.value.displayHost)
    }

    @Test
    fun handlesAdBlockTogglePanelFilterFailureAndNavigationDetails() {
        val controller = BrowserController(bundledMetadata())

        assertTrue(controller.state.value.isAdBlockEnabled)
        assertFalse(controller.toggleAdBlock())
        assertFalse(controller.state.value.isAdBlockEnabled)
        assertTrue(controller.toggleAdBlock())
        assertTrue(controller.state.value.isAdBlockEnabled)

        assertFalse(controller.closeAdBlockPanelIfOpen())
        controller.toggleAdBlockPanel()
        assertTrue(controller.closeAdBlockPanelIfOpen())
        assertFalse(controller.state.value.isAdBlockPanelOpen)

        controller.onStartFilterUpdate()
        assertTrue(controller.state.value.isUpdatingFilters)
        controller.onFinishFilterUpdate(UpdateResult.Failure("Gagal mengunduh"))
        assertFalse(controller.state.value.isUpdatingFilters)
        assertEquals("Gagal mengunduh", controller.state.value.filterUpdateMessage)
        assertEquals("Bawaan (AdGuard DNS + ABPindo)", controller.state.value.filterMetadata.sourceLabel)

        controller.toggleAdBlockPanel()
        assertEquals(
            "https://duckduckgo.com/?q=berita+privasi",
            controller.onSubmitInput("berita privasi")
        )
        assertFalse(controller.state.value.isAdBlockPanelOpen)
        assertEquals(ScreenMode.BROWSING, controller.state.value.screenMode)

        controller.onProgress(-5)
        assertEquals(0, controller.state.value.progress)
        controller.onProgress(120)
        assertEquals(100, controller.state.value.progress)
        controller.onPageStop(success = true)
        assertFalse(controller.state.value.isLoading)
        assertEquals(100, controller.state.value.progress)

        controller.onStatsUpdate(StatsUpdate(2, listOf(DomainCount("ads.id", 2))))
        controller.onLocationChange("https://duckduckgo.com/?q=privasi+baru")
        assertEquals("duckduckgo.com", controller.state.value.displayHost)
        assertEquals(2, controller.state.value.blockedCount)

        controller.onPageStart("https://example.org")
        controller.onPageStop(success = false)
        assertFalse(controller.state.value.isLoading)
        assertEquals(0, controller.state.value.progress)
    }

    @Test
    fun onSessionRecoveringPreservesBrowsingUrlAndResetsStatsWhileNoOpOnHome() {
        val controller = BrowserController(bundledMetadata())

        // No-op when on HOME
        controller.onSessionRecovering()
        assertEquals(ScreenMode.HOME, controller.state.value.screenMode)
        assertFalse(controller.state.value.isLoading)
        assertEquals("", controller.state.value.currentUrl)

        // Preserves URL/host in BROWSING, resets blocked stats, sets isLoading=true and progress=0
        controller.onSubmitInput("https://accounts.google.com/signup")
        controller.onPageStart("https://accounts.google.com/signup")
        controller.onProgress(80)
        controller.onPageStop(success = true)
        controller.onStatsUpdate(StatsUpdate(4, listOf(DomainCount("ads.example", 4))))

        controller.onSessionRecovering()

        val recovering = controller.state.value
        assertEquals(ScreenMode.BROWSING, recovering.screenMode)
        assertEquals("https://accounts.google.com/signup", recovering.currentUrl)
        assertEquals("accounts.google.com", recovering.displayHost)
        assertTrue(recovering.isLoading)
        assertEquals(0, recovering.progress)
        assertEquals(0, recovering.blockedCount)
        assertEquals(emptyList<DomainCount>(), recovering.topBlockedDomains)
    }
}
