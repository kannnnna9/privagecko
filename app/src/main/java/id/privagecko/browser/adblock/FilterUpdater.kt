package id.privagecko.browser.adblock

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun interface FilterHttpClient {
    suspend fun fetchText(url: String): String
}

class UrlConnectionFilterHttpClient(
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val userAgent: String = DEFAULT_USER_AGENT
) : FilterHttpClient {

    override suspend fun fetchText(url: String): String = withContext(Dispatchers.IO) {
        val parsedUrl = try {
            URI.create(url).toURL()
        } catch (e: Exception) {
            throw IOException("URL filter tidak valid: $url", e)
        }
        val connection = (parsedUrl.openConnection() as? HttpURLConnection)
            ?: throw IOException("URL tidak mendukung HTTP/HTTPS: $url")
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = true
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", "text/plain, */*;q=0.8")
            connection.connect()

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                throw IOException("HTTP $responseCode saat mengunduh $url")
            }

            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                reader.readText()
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
        const val DEFAULT_USER_AGENT = "PrivaGecko/1.0"
    }
}

sealed class UpdateResult {
    data class Success(val metadata: FilterMetadata) : UpdateResult()
    data class Failure(val userMessage: String) : UpdateResult()
}

class FilterUpdater(
    private val store: FilterStore,
    private val httpClient: FilterHttpClient = UrlConnectionFilterHttpClient(),
    private val minValidDomains: Int = DEFAULT_MIN_VALID_DOMAINS,
    private val clockIso: () -> String = { Instant.now().truncatedTo(ChronoUnit.SECONDS).toString() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun updateFromOfficialSources(): UpdateResult = withContext(ioDispatcher) {
        val adguardText = when (val fetchResult = fetchSourceText(ADGUARD_DNS_URL)) {
            is FetchSourceOutcome.Content -> fetchResult.text
            is FetchSourceOutcome.Failed -> return@withContext UpdateResult.Failure(fetchResult.userMessage)
        }
        val abpindoText = when (val fetchResult = fetchSourceText(ABPINDO_URL)) {
            is FetchSourceOutcome.Content -> fetchResult.text
            is FetchSourceOutcome.Failed -> return@withContext UpdateResult.Failure(fetchResult.userMessage)
        }

        val adguardRules = FilterListParser.parseText(adguardText)
        val abpindoRules = FilterListParser.parseText(abpindoText)

        val mergedAllowed = LinkedHashSet<String>(
            adguardRules.allowedDomains.size + abpindoRules.allowedDomains.size
        ).apply {
            addAll(adguardRules.allowedDomains)
            addAll(abpindoRules.allowedDomains)
        }
        val mergedBlocked = LinkedHashSet<String>(
            adguardRules.blockedDomains.size + abpindoRules.blockedDomains.size
        ).apply {
            addAll(adguardRules.blockedDomains)
            addAll(abpindoRules.blockedDomains)
        }
        val finalBlocked = mergedBlocked - mergedAllowed

        if (finalBlocked.size < minValidDomains) {
            return@withContext UpdateResult.Failure(
                "Jumlah domain filter terlalu sedikit (${finalBlocked.size} domain); daftar filter sebelumnya tetap dipertahankan."
            )
        }

        val metadata = FilterMetadata(
            domainCount = finalBlocked.size,
            allowCount = mergedAllowed.size,
            updatedAtIso = clockIso(),
            sourceLabel = OFFICIAL_SOURCE_LABEL
        )

        try {
            store.saveAtomically(
                rules = ParsedFilterRules(
                    blockedDomains = finalBlocked,
                    allowedDomains = mergedAllowed
                ),
                metadata = metadata
            )
            UpdateResult.Success(metadata)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            UpdateResult.Failure(
                "Gagal menyimpan daftar filter ke penyimpanan lokal; daftar filter sebelumnya tetap dipertahankan."
            )
        }
    }

    private suspend fun fetchSourceText(url: String): FetchSourceOutcome {
        val text = try {
            httpClient.fetchText(url)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            return FetchSourceOutcome.Failed(
                "Gagal mengunduh pembaruan filter. Periksa koneksi internet Anda; daftar filter sebelumnya tetap dipertahankan."
            )
        } catch (_: Exception) {
            return FetchSourceOutcome.Failed(
                "Terjadi kesalahan saat mengunduh pembaruan filter; daftar filter sebelumnya tetap dipertahankan."
            )
        }

        if (text.isBlank()) {
            return FetchSourceOutcome.Failed(
                "Respons server pembaruan filter kosong; daftar filter sebelumnya tetap dipertahankan."
            )
        }

        if (looksLikeHtmlResponse(text)) {
            return FetchSourceOutcome.Failed(
                "Respons bukan daftar filter valid (terdeteksi halaman HTML/portal jaringan); daftar filter sebelumnya tetap dipertahankan."
            )
        }

        return FetchSourceOutcome.Content(text)
    }

    private fun looksLikeHtmlResponse(text: String): Boolean {
        var idx = 0
        val len = text.length
        while (idx < len && (text[idx] == '\uFEFF' || text[idx].isWhitespace())) {
            idx++
        }
        if (idx >= len) return false
        val head = text.substring(idx, minOf(len, idx + 2048)).lowercase(Locale.ROOT)
        return head.startsWith("<!doctype") ||
            head.startsWith("<html") ||
            (head.startsWith("<") && head.contains("<html"))
    }

    private sealed class FetchSourceOutcome {
        data class Content(val text: String) : FetchSourceOutcome()
        data class Failed(val userMessage: String) : FetchSourceOutcome()
    }

    companion object {
        const val ADGUARD_DNS_URL =
            "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt"
        const val ABPINDO_URL =
            "https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt"
        const val OFFICIAL_SOURCE_LABEL = "Online (AdGuard + ABPindo)"
        const val DEFAULT_MIN_VALID_DOMAINS = 1000
    }
}
