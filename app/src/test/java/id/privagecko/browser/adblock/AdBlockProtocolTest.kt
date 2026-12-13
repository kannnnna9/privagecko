package id.privagecko.browser.adblock

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockProtocolTest {

    @Test
    fun chunks205kDomainsStayingStrictlyUnderMaxChunkBytes() {
        val blockedDomains = (0 until 205_000).map { "ad-$it.tracker.example" }
        val allowedDomains = (0 until 50).map { "allow-$it.safe.example" }

        val messages = AdBlockProtocol.buildFilterSyncMessages(
            blockedDomains = blockedDomains,
            allowedDomains = allowedDomains
        )

        assertTrue("Expected at least start + 1 chunk + commit", messages.size >= 3)

        val startMsg = messages.first()
        assertEquals("filter_sync_start", startMsg.getString("type"))
        val totalChunks = startMsg.getInt("totalChunks")
        assertEquals(messages.size - 2, totalChunks)
        assertTrue(totalChunks > 1)

        val commitMsg = messages.last()
        assertEquals("filter_sync_commit", commitMsg.getString("type"))
        assertEquals(totalChunks, commitMsg.getInt("totalChunks"))

        val reconstructedBlocked = ArrayList<String>(blockedDomains.size)
        val reconstructedAllowed = ArrayList<String>(allowedDomains.size)

        for (msg in messages) {
            val serializedBytes = msg.toString().toByteArray(Charsets.UTF_8).size
            assertTrue(
                "Message exceeded MAX_CHUNK_BYTES (${AdBlockProtocol.MAX_CHUNK_BYTES}): $serializedBytes",
                serializedBytes <= AdBlockProtocol.MAX_CHUNK_BYTES
            )
        }

        for (chunkIndex in 0 until totalChunks) {
            val chunkMsg = messages[chunkIndex + 1]
            assertEquals("filter_sync_chunk", chunkMsg.getString("type"))
            assertEquals(chunkIndex, chunkMsg.getInt("index"))

            val blockedArray = chunkMsg.getJSONArray("blocked")
            for (i in 0 until blockedArray.length()) {
                reconstructedBlocked.add(blockedArray.getString(i))
            }

            val allowedArray = chunkMsg.getJSONArray("allowed")
            for (i in 0 until allowedArray.length()) {
                reconstructedAllowed.add(allowedArray.getString(i))
            }
        }

        assertEquals(blockedDomains, reconstructedBlocked)
        assertEquals(allowedDomains, reconstructedAllowed)
    }

    @Test
    fun buildsToggleResetAndParsesStatsMessages() {
        val disableMsg = AdBlockProtocol.buildToggleMessage(false)
        assertEquals("set_enabled", disableMsg.getString("type"))
        assertEquals(false, disableMsg.getBoolean("enabled"))

        val enableMsg = AdBlockProtocol.buildToggleMessage(true)
        assertEquals("set_enabled", enableMsg.getString("type"))
        assertEquals(true, enableMsg.getBoolean("enabled"))

        val resetMsg = AdBlockProtocol.buildResetStatsMessage()
        assertEquals("reset_stats", resetMsg.getString("type"))

        val statsJson = JSONObject(
            """{"type":"stats","blockedCount":12,"topDomains":[{"domain":"doubleclick.net","count":5}]}"""
        )
        val parsed = AdBlockProtocol.parseStatsMessage(statsJson)
        assertEquals(
            StatsUpdate(
                blockedCount = 12,
                topDomains = listOf(DomainCount(domain = "doubleclick.net", count = 5))
            ),
            parsed
        )

        assertNull(AdBlockProtocol.parseStatsMessage(JSONObject("""{"type":"other","blockedCount":1}""")))
        assertNull(AdBlockProtocol.parseStatsMessage(JSONObject("""{"type":"stats","blockedCount":-1}""")))
        assertNull(AdBlockProtocol.parseStatsMessage(JSONObject("""{"type":"stats"}""")))
        assertNull(AdBlockProtocol.parseStatsMessage(JSONObject("""{"type":"stats","blockedCount":3,"topDomains":"bad"}""")))

        val withMalformedItem = JSONObject().apply {
            put("type", "stats")
            put("blockedCount", 4.0)
            put(
                "topDomains",
                JSONArray().apply {
                    put(JSONObject("""{"domain":"ads.example","count":4}"""))
                    put(JSONObject("""{"domain":"","count":2}"""))
                    put(JSONObject("""{"domain":"bad.example","count":-1}"""))
                    put(JSONObject("""{"domain":"frac.example","count":1.5}"""))
                    put("not-an-object")
                }
            )
        }
        assertEquals(
            StatsUpdate(
                blockedCount = 4,
                topDomains = listOf(DomainCount(domain = "ads.example", count = 4))
            ),
            AdBlockProtocol.parseStatsMessage(withMalformedItem)
        )
        assertNull(
            AdBlockProtocol.parseStatsMessage(
                JSONObject().put("type", "stats").put("blockedCount", 2.5)
            )
        )
    }

    @Test
    fun handlesEmptyListsAndTightCustomChunkBudgets() {
        val emptyMessages = AdBlockProtocol.buildFilterSyncMessages(
            blockedDomains = emptyList(),
            allowedDomains = emptyList()
        )
        assertEquals(2, emptyMessages.size)
        assertEquals("filter_sync_start", emptyMessages[0].getString("type"))
        assertEquals(0, emptyMessages[0].getInt("totalChunks"))
        assertEquals("filter_sync_commit", emptyMessages[1].getString("type"))
        assertEquals(0, emptyMessages[1].getInt("totalChunks"))

        val blocked = (0 until 30).map { "tracker-$it.ads.example" }
        val allowed = (0 until 10).map { "allow-$it.safe.example" }
        val tightBudget = 220

        val tightMessages = AdBlockProtocol.buildFilterSyncMessages(
            blockedDomains = blocked,
            allowedDomains = allowed,
            maxChunkBytes = tightBudget
        )

        val totalChunks = tightMessages.first().getInt("totalChunks")
        assertTrue(totalChunks > 2)
        assertEquals(totalChunks + 2, tightMessages.size)

        val reassembledBlocked = ArrayList<String>()
        val reassembledAllowed = ArrayList<String>()
        for (msg in tightMessages) {
            val bytes = msg.toString().toByteArray(Charsets.UTF_8).size
            assertTrue("Message exceeded tight budget $tightBudget: $bytes", bytes <= tightBudget)
        }
        for (i in 0 until totalChunks) {
            val chunk = tightMessages[i + 1]
            val bArr = chunk.getJSONArray("blocked")
            for (j in 0 until bArr.length()) reassembledBlocked.add(bArr.getString(j))
            val aArr = chunk.getJSONArray("allowed")
            for (j in 0 until aArr.length()) reassembledAllowed.add(aArr.getString(j))
        }
        assertEquals(blocked, reassembledBlocked)
        assertEquals(allowed, reassembledAllowed)

        // Multi-byte UTF-8 input is budgeted by UTF-8 byte length, not String.length
        val utf8Entries = (0 until 12).map { "iklan-\u2605-$it.contoh.id" }
        val utf8Messages = AdBlockProtocol.buildFilterSyncMessages(
            blockedDomains = utf8Entries,
            allowedDomains = emptyList(),
            maxChunkBytes = 160
        )
        for (msg in utf8Messages) {
            assertTrue(msg.toString().toByteArray(Charsets.UTF_8).size <= 160)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsChunkBudgetSmallerThanSingleMessageHeader() {
        AdBlockProtocol.buildFilterSyncMessages(
            blockedDomains = listOf("ads.example.com"),
            allowedDomains = emptyList(),
            maxChunkBytes = 40
        )
    }

    @Test
    fun adBlockStatsTrackerClearsInMemoryOnReset() {
        val tracker = AdBlockStatsTracker()
        assertEquals(StatsUpdate(0, emptyList()), tracker.snapshot())

        val mutableDomains = mutableListOf(
            DomainCount("doubleclick.net", 8),
            DomainCount("googlesyndication.com", 4)
        )
        val update = StatsUpdate(
            blockedCount = 12,
            topDomains = mutableDomains
        )
        tracker.applyFromExtension(update)
        mutableDomains.clear()
        assertEquals(2, tracker.snapshot().topDomains.size)
        assertEquals(12, tracker.snapshot().blockedCount)

        tracker.reset()
        assertEquals(StatsUpdate(0, emptyList()), tracker.snapshot())
    }
}
