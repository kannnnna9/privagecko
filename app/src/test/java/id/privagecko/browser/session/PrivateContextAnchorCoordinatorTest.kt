package id.privagecko.browser.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateContextAnchorCoordinatorTest {

    private class FakeAnchorSession {
        var open: Boolean = true
        var priorityReinforcedCount: Int = 0
        var closeCallCount: Int = 0
    }

    private class Harness {
        val createdAnchors = mutableListOf<FakeAnchorSession>()
        val closedAnchors = mutableListOf<FakeAnchorSession>()

        val coordinator = PrivateContextAnchorCoordinator<FakeAnchorSession>(
            createAndOpenAnchor = {
                FakeAnchorSession().also { createdAnchors.add(it) }
            },
            isAnchorOpen = { it.open },
            reinforceAnchorPriority = { it.priorityReinforcedCount++ },
            closeAnchor = { session ->
                session.closeCallCount++
                session.open = false
                closedAnchors.add(session)
            }
        )
    }

    @Test
    fun homeModeDoesNotCreateAnchorAndReleasesExistingAnchor() {
        val harness = Harness()
        val coordinator = harness.coordinator

        assertNull(coordinator.syncForScreenMode(ScreenMode.HOME))
        assertNull(coordinator.anchor)
        assertEquals(0, harness.createdAnchors.size)

        val anchor = coordinator.syncForScreenMode(ScreenMode.BROWSING)
        assertNotNull(anchor)
        assertSame(anchor, coordinator.anchor)
        assertEquals(1, harness.createdAnchors.size)

        assertNull(coordinator.syncForScreenMode(ScreenMode.HOME))
        assertNull(coordinator.anchor)
        assertEquals(listOf(anchor), harness.closedAnchors)
        assertEquals(1, anchor!!.closeCallCount)
        assertFalse(anchor.open)
    }

    @Test
    fun browsingModeReusesOpenAnchorAndReinforcesPriority() {
        val harness = Harness()
        val coordinator = harness.coordinator

        val first = coordinator.syncForScreenMode(ScreenMode.BROWSING)!!
        assertEquals(1, harness.createdAnchors.size)
        assertEquals(1, first.priorityReinforcedCount)

        val second = coordinator.syncForScreenMode(ScreenMode.BROWSING)!!
        assertSame(first, second)
        assertEquals(1, harness.createdAnchors.size)
        assertEquals(2, first.priorityReinforcedCount)

        coordinator.reinforceIfOpen()
        assertEquals(3, first.priorityReinforcedCount)
        assertEquals(1, harness.createdAnchors.size)
    }

    @Test
    fun interruptedAnchorClearsWithoutBackgroundRespawnAndRecreatesOnForeground() {
        val harness = Harness()
        val coordinator = harness.coordinator

        val first = coordinator.syncForScreenMode(ScreenMode.BROWSING)!!
        assertTrue(coordinator.onAnchorInterrupted(first))

        assertNull(coordinator.anchor)
        assertEquals(listOf(first), harness.closedAnchors)
        assertEquals(1, first.closeCallCount)
        assertEquals(1, harness.createdAnchors.size)

        // Background reinforceIfOpen must not respawn a dead anchor
        coordinator.reinforceIfOpen()
        assertNull(coordinator.anchor)
        assertEquals(1, harness.createdAnchors.size)

        // Foreground syncForScreenMode(BROWSING) creates a fresh anchor
        val recreated = coordinator.syncForScreenMode(ScreenMode.BROWSING)!!
        assertNotSame(first, recreated)
        assertSame(recreated, coordinator.anchor)
        assertEquals(2, harness.createdAnchors.size)
        assertEquals(1, recreated.priorityReinforcedCount)
    }

    @Test
    fun staleInterruptedAnchorCallbackIsIgnored() {
        val harness = Harness()
        val coordinator = harness.coordinator

        val oldAnchor = coordinator.syncForScreenMode(ScreenMode.BROWSING)!!
        assertTrue(coordinator.onAnchorInterrupted(oldAnchor))

        val currentAnchor = coordinator.syncForScreenMode(ScreenMode.BROWSING)!!
        val initialCloseCount = currentAnchor.closeCallCount

        assertFalse(coordinator.onAnchorInterrupted(oldAnchor))
        assertSame(currentAnchor, coordinator.anchor)
        assertTrue(currentAnchor.open)
        assertEquals(initialCloseCount, currentAnchor.closeCallCount)
    }

    @Test
    fun externallyClosedAnchorIsCleanedUpWithoutRespawnOnReinforceAndReplacedOnBrowsingSync() {
        val harness = Harness()
        val coordinator = harness.coordinator

        val first = coordinator.syncForScreenMode(ScreenMode.BROWSING)!!
        val reinforcedBeforeClose = first.priorityReinforcedCount
        first.open = false

        coordinator.reinforceIfOpen()
        assertNull(coordinator.anchor)
        assertEquals(listOf(first), harness.closedAnchors)
        assertEquals(1, first.closeCallCount)
        assertEquals(reinforcedBeforeClose, first.priorityReinforcedCount)
        assertEquals(1, harness.createdAnchors.size)

        val second = coordinator.syncForScreenMode(ScreenMode.BROWSING)!!
        assertNotSame(first, second)
        assertTrue(second.open)
        assertSame(second, coordinator.anchor)
        assertEquals(2, harness.createdAnchors.size)
        assertEquals(1, second.priorityReinforcedCount)
    }

    @Test
    fun releaseClosesAnchorAndIsIdempotent() {
        val harness = Harness()
        val coordinator = harness.coordinator

        val anchor = coordinator.syncForScreenMode(ScreenMode.BROWSING)!!
        coordinator.release()
        coordinator.release()

        assertNull(coordinator.anchor)
        assertEquals(1, anchor.closeCallCount)
        assertEquals(listOf(anchor), harness.closedAnchors)
    }
}
