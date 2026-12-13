package id.privagecko.browser.adblock

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FilterUpdaterTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun mergesOfficialSourcesAndSavesMetadata() = runTest {
        val store = FilterStore(tempFolder.newFolder("adblock_merge"))
        val requestedUrls = mutableListOf<String>()
        val client = FilterHttpClient { url ->
            requestedUrls += url
            when (url) {
                FilterUpdater.ADGUARD_DNS_URL -> """
                    ! AdGuard DNS Filter
                    ||ads.example.com^
                    ||shared.tracker.net^${'$'}third-party
                    @@||ok.ads.example^
                """.trimIndent()

                FilterUpdater.ABPINDO_URL -> """
                    [Adblock Plus 2.0]
                    ||iklan.id^
                    ||shared.tracker.net^
                    ||ok.ads.example^
                    ||allowed-only.id^
                    @@||allowed-only.id^
                """.trimIndent()

                else -> error("Unexpected URL: $url")
            }
        }
        val updater = FilterUpdater(
            store = store,
            httpClient = client,
            minValidDomains = 3,
            clockIso = { "2026-12-13T11:30:00Z" }
        )

        val result = updater.updateFromOfficialSources()

        val expectedMeta = FilterMetadata(
            domainCount = 3,
            allowCount = 2,
            updatedAtIso = "2026-12-13T11:30:00Z",
            sourceLabel = "Online (AdGuard + ABPindo)"
        )
        assertEquals(UpdateResult.Success(expectedMeta), result)
        assertEquals(listOf(FilterUpdater.ADGUARD_DNS_URL, FilterUpdater.ABPINDO_URL), requestedUrls)
        assertEquals(
            StoredFilters(
                blockedDomains = listOf("ads.example.com", "iklan.id", "shared.tracker.net"),
                allowedDomains = listOf("allowed-only.id", "ok.ads.example"),
                metadata = expectedMeta
            ),
            store.loadOverride()
        )
    }

    @Test
    fun shouldKeepExistingFiltersWhenResponseIsHtmlOrTooSmall() = runTest {
        val store = FilterStore(tempFolder.newFolder("adblock_html"))
        val seedDomains = (1..500).map { "seed-$it.ads.example" }.toSet()
        val seedAllow = setOf("seed-ok.example")
        val seedMeta = FilterMetadata(
            domainCount = 500,
            allowCount = 1,
            updatedAtIso = "2026-12-13T01:00:00Z",
            sourceLabel = "Online (AdGuard + ABPindo)"
        )
        store.saveAtomically(ParsedFilterRules(seedDomains, seedAllow), seedMeta)
        val expectedSeed = StoredFilters(
            blockedDomains = seedDomains.sorted(),
            allowedDomains = listOf("seed-ok.example"),
            metadata = seedMeta
        )

        val htmlUpdater = FilterUpdater(
            store = store,
            httpClient = FilterHttpClient { "<html><body>503 Service Unavailable</body></html>" },
            minValidDomains = 1000
        )
        val htmlResult = htmlUpdater.updateFromOfficialSources()
        assertTrue(htmlResult is UpdateResult.Failure)
        assertTrue((htmlResult as UpdateResult.Failure).userMessage.isNotBlank())
        assertEquals(expectedSeed, store.loadOverride())

        val doctypeUpdater = FilterUpdater(
            store = store,
            httpClient = FilterHttpClient { url ->
                if (url == FilterUpdater.ADGUARD_DNS_URL) {
                    (1..1200).joinToString("\n") { "||valid-$it.example^" }
                } else {
                    "  \n<!DOCTYPE html><html><head><title>Portal</title></head></html>"
                }
            },
            minValidDomains = 1000
        )
        val doctypeResult = doctypeUpdater.updateFromOfficialSources()
        assertTrue(doctypeResult is UpdateResult.Failure)
        assertEquals(expectedSeed, store.loadOverride())

        val tooSmallUpdater = FilterUpdater(
            store = store,
            httpClient = FilterHttpClient { "||only-one.example^\n" },
            minValidDomains = 1000
        )
        val tooSmallResult = tooSmallUpdater.updateFromOfficialSources()
        assertTrue(tooSmallResult is UpdateResult.Failure)
        assertEquals(expectedSeed, store.loadOverride())

        val emptyResponseUpdater = FilterUpdater(
            store = store,
            httpClient = FilterHttpClient { url ->
                if (url == FilterUpdater.ADGUARD_DNS_URL) {
                    (1..1200).joinToString("\n") { "||valid-$it.example^" }
                } else {
                    "   \n  "
                }
            },
            minValidDomains = 1000
        )
        val emptyResult = emptyResponseUpdater.updateFromOfficialSources()
        assertTrue(emptyResult is UpdateResult.Failure)
        assertEquals(expectedSeed, store.loadOverride())
    }

    @Test
    fun shouldPreserveExistingFiltersWhenNetworkFails() = runTest {
        val store = FilterStore(tempFolder.newFolder("adblock_network_err"))
        val seedMeta = FilterMetadata(
            domainCount = 2,
            allowCount = 0,
            updatedAtIso = "2026-12-13T01:00:00Z",
            sourceLabel = "Online (AdGuard + ABPindo)"
        )
        store.saveAtomically(
            ParsedFilterRules(setOf("keep1.ads.example", "keep2.ads.example"), emptySet()),
            seedMeta
        )

        val updater = FilterUpdater(
            store = store,
            httpClient = FilterHttpClient { throw IOException("timeout") },
            minValidDomains = 2
        )

        val result = updater.updateFromOfficialSources()
        assertTrue(result is UpdateResult.Failure)
        val message = (result as UpdateResult.Failure).userMessage
        assertTrue(message.isNotBlank())
        assertTrue(
            message.contains("Gagal", ignoreCase = true) ||
                message.contains("koneksi", ignoreCase = true)
        )
        assertEquals(
            StoredFilters(
                blockedDomains = listOf("keep1.ads.example", "keep2.ads.example"),
                allowedDomains = emptyList(),
                metadata = seedMeta
            ),
            store.loadOverride()
        )
    }

    @Test
    fun rejectsWhenAllowlistSubtractionLeavesTooFewDomainsAndWritesNothingOnEmptyStore() = runTest {
        val store = FilterStore(tempFolder.newFolder("adblock_disjoint_check"))
        val updater = FilterUpdater(
            store = store,
            httpClient = FilterHttpClient { url ->
                when (url) {
                    FilterUpdater.ADGUARD_DNS_URL -> "||a.com^\n||b.com^\n||c.com^"
                    FilterUpdater.ABPINDO_URL -> "@@||c.com^\n"
                    else -> ""
                }
            },
            minValidDomains = 3
        )

        val result = updater.updateFromOfficialSources()
        assertTrue(result is UpdateResult.Failure)
        assertNull(store.loadOverride())
    }

    @Test
    fun urlConnectionFilterHttpClientFetchesUtf8AndRejectsHttpError() = runTest {
        var capturedUserAgent: String? = null
        val serverSocket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            repeat(2) {
                serverSocket.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val requestLine = reader.readLine().orEmpty()
                    val path = requestLine.split(" ").getOrNull(1).orEmpty()
                    while (true) {
                        val header = reader.readLine() ?: break
                        if (header.isEmpty()) break
                        if (header.startsWith("User-Agent:", ignoreCase = true)) {
                            capturedUserAgent = header.substringAfter(':').trim()
                        }
                    }

                    val (statusLine, bodyBytes) = if (path == "/ok") {
                        "HTTP/1.1 200 OK" to "! Filter Iklan — Indonesia\n||iklan.example.id^\n".toByteArray(Charsets.UTF_8)
                    } else {
                        "HTTP/1.1 503 Service Unavailable" to "<html><body>503</body></html>".toByteArray(Charsets.UTF_8)
                    }
                    val headers = (
                        "$statusLine\r\n" +
                            "Content-Type: text/plain; charset=utf-8\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII)
                    socket.getOutputStream().apply {
                        write(headers)
                        write(bodyBytes)
                        flush()
                    }
                }
            }
        }
        try {
            val port = serverSocket.localPort
            val client = UrlConnectionFilterHttpClient(connectTimeoutMs = 2000, readTimeoutMs = 2000)

            val text = client.fetchText("http://127.0.0.1:$port/ok")
            assertEquals("! Filter Iklan — Indonesia\n||iklan.example.id^\n", text)
            assertEquals("PrivaGecko/1.0", capturedUserAgent)

            var threwIo = false
            try {
                client.fetchText("http://127.0.0.1:$port/error503")
            } catch (_: IOException) {
                threwIo = true
            }
            assertTrue("Expected IOException on HTTP 503", threwIo)
        } finally {
            serverSocket.close()
            serverThread.join(2000)
        }
    }

    @Test
    fun enforcesDefaultMinimum1000DomainsAndGeneratesIsoTimestamp() = runTest {
        val store = FilterStore(tempFolder.newFolder("adblock_default_min"))
        var domainCountToReturn = 999
        val updater = FilterUpdater(
            store = store,
            httpClient = FilterHttpClient { url ->
                if (url == FilterUpdater.ADGUARD_DNS_URL) {
                    (1..domainCountToReturn).joinToString("\n") { "||d$it.ads.example^" }
                } else {
                    "! ABPindo header\n"
                }
            }
        )

        val belowThresholdResult = updater.updateFromOfficialSources()
        assertTrue(belowThresholdResult is UpdateResult.Failure)
        assertNull(store.loadOverride())

        domainCountToReturn = 1000
        val atThresholdResult = updater.updateFromOfficialSources()
        assertTrue(atThresholdResult is UpdateResult.Success)
        val meta = (atThresholdResult as UpdateResult.Success).metadata
        assertEquals(1000, meta.domainCount)
        assertEquals(0, meta.allowCount)
        assertEquals("Online (AdGuard + ABPindo)", meta.sourceLabel)
        assertTrue(meta.updatedAtIso.endsWith("Z"))
        Instant.parse(meta.updatedAtIso)
        assertEquals(1000, store.loadOverride()?.blockedDomains?.size)
    }

    @Test
    fun dispatchesWorkOntoInjectedIoDispatcher() = runTest {
        val store = FilterStore(tempFolder.newFolder("adblock_dispatcher"))
        val callerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "privagecko-caller-main")
        }
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "privagecko-injected-io")
        }
        val baseIoDispatcher = ioExecutor.asCoroutineDispatcher()
        val ioDispatchCount = AtomicInteger(0)
        val recordingIoDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                ioDispatchCount.incrementAndGet()
                baseIoDispatcher.dispatch(context, block)
            }
        }

        try {
            val fetchThreads = mutableListOf<String>()
            var clockThreadName: String? = null
            val updater = FilterUpdater(
                store = store,
                httpClient = FilterHttpClient { url ->
                    fetchThreads += Thread.currentThread().name
                    when (url) {
                        FilterUpdater.ADGUARD_DNS_URL -> "||a.com^\n||b.com^\n"
                        FilterUpdater.ABPINDO_URL -> "||c.id^\n"
                        else -> ""
                    }
                },
                minValidDomains = 3,
                clockIso = {
                    clockThreadName = Thread.currentThread().name
                    "2026-12-13T11:10:00Z"
                },
                ioDispatcher = recordingIoDispatcher
            )

            var callerThreadBefore: String? = null
            var callerThreadAfter: String? = null
            val result = withContext(callerExecutor.asCoroutineDispatcher()) {
                callerThreadBefore = Thread.currentThread().name
                val outcome = updater.updateFromOfficialSources()
                callerThreadAfter = Thread.currentThread().name
                outcome
            }

            assertEquals("privagecko-caller-main", callerThreadBefore)
            assertEquals("privagecko-caller-main", callerThreadAfter)
            assertTrue("Expected ioDispatcher.dispatch to be invoked", ioDispatchCount.get() >= 1)
            assertEquals(listOf("privagecko-injected-io", "privagecko-injected-io"), fetchThreads)
            assertEquals("privagecko-injected-io", clockThreadName)
            assertNotEquals(callerThreadBefore, clockThreadName)
            assertEquals(
                UpdateResult.Success(
                    FilterMetadata(3, 0, "2026-12-13T11:10:00Z", "Online (AdGuard + ABPindo)")
                ),
                result
            )
            assertEquals(listOf("a.com", "b.com", "c.id"), store.loadOverride()?.blockedDomains)
        } finally {
            callerExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }
}
