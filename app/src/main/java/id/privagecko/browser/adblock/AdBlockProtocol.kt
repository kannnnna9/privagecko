package id.privagecko.browser.adblock

import org.json.JSONArray
import org.json.JSONObject

data class DomainCount(
    val domain: String,
    val count: Int
)

data class StatsUpdate(
    val blockedCount: Int,
    val topDomains: List<DomainCount>
)

object AdBlockProtocol {
    const val MAX_CHUNK_BYTES = 200_000
    const val NATIVE_APP_ID = "privagecko_adblock"

    private const val KEY_TYPE = "type"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_TOTAL_CHUNKS = "totalChunks"
    private const val KEY_INDEX = "index"
    private const val KEY_BLOCKED = "blocked"
    private const val KEY_ALLOWED = "allowed"
    private const val KEY_BLOCKED_COUNT = "blockedCount"
    private const val KEY_TOP_DOMAINS = "topDomains"
    private const val KEY_DOMAIN = "domain"
    private const val KEY_COUNT = "count"

    private const val TYPE_SET_ENABLED = "set_enabled"
    private const val TYPE_RESET_STATS = "reset_stats"
    private const val TYPE_FILTER_SYNC_START = "filter_sync_start"
    private const val TYPE_FILTER_SYNC_CHUNK = "filter_sync_chunk"
    private const val TYPE_FILTER_SYNC_COMMIT = "filter_sync_commit"
    private const val TYPE_STATS = "stats"

    fun buildToggleMessage(enabled: Boolean): JSONObject = JSONObject().apply {
        put(KEY_TYPE, TYPE_SET_ENABLED)
        put(KEY_ENABLED, enabled)
    }

    fun buildResetStatsMessage(): JSONObject = JSONObject().apply {
        put(KEY_TYPE, TYPE_RESET_STATS)
    }

    fun buildFilterSyncMessages(
        blockedDomains: List<String>,
        allowedDomains: List<String>,
        maxChunkBytes: Int = MAX_CHUNK_BYTES
    ): List<JSONObject> {
        require(maxChunkBytes > 0) { "maxChunkBytes must be positive, got $maxChunkBytes" }

        val cleanBlocked = blockedDomains
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val cleanAllowed = allowedDomains
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        if (cleanBlocked.isEmpty() && cleanAllowed.isEmpty()) {
            val startMsg = buildSyncStartMessage(totalChunks = 0)
            val commitMsg = buildSyncCommitMessage(totalChunks = 0)
            require(utf8ByteSize(startMsg) <= maxChunkBytes) {
                "maxChunkBytes ($maxChunkBytes) is smaller than filter_sync_start header"
            }
            require(utf8ByteSize(commitMsg) <= maxChunkBytes) {
                "maxChunkBytes ($maxChunkBytes) is smaller than filter_sync_commit header"
            }
            return listOf(startMsg, commitMsg)
        }

        val chunkMessages = ArrayList<JSONObject>()
        var blockedIndex = 0
        var allowedIndex = 0

        while (blockedIndex < cleanBlocked.size || allowedIndex < cleanAllowed.size) {
            val chunkIndex = chunkMessages.size
            val chunkBlocked = ArrayList<String>()
            val chunkAllowed = ArrayList<String>()

            val baseBytes = utf8ByteSize(buildSyncChunkMessage(chunkIndex, emptyList(), emptyList()))
            require(baseBytes <= maxChunkBytes) {
                "maxChunkBytes ($maxChunkBytes) is smaller than filter_sync_chunk header ($baseBytes bytes)"
            }
            var estimatedBytes = baseBytes

            while (blockedIndex < cleanBlocked.size) {
                val domain = cleanBlocked[blockedIndex]
                val delta = quotedUtf8ByteSize(domain) + if (chunkBlocked.isEmpty()) 0 else 1
                if (estimatedBytes + delta > maxChunkBytes) {
                    if (chunkBlocked.isEmpty() && chunkAllowed.isEmpty()) {
                        throw IllegalArgumentException(
                            "Domain '$domain' exceeds maxChunkBytes ($maxChunkBytes)"
                        )
                    }
                    break
                }
                chunkBlocked.add(domain)
                estimatedBytes += delta
                blockedIndex++
            }

            while (allowedIndex < cleanAllowed.size) {
                val domain = cleanAllowed[allowedIndex]
                val delta = quotedUtf8ByteSize(domain) + if (chunkAllowed.isEmpty()) 0 else 1
                if (estimatedBytes + delta > maxChunkBytes) {
                    if (chunkBlocked.isEmpty() && chunkAllowed.isEmpty()) {
                        throw IllegalArgumentException(
                            "Domain '$domain' exceeds maxChunkBytes ($maxChunkBytes)"
                        )
                    }
                    break
                }
                chunkAllowed.add(domain)
                estimatedBytes += delta
                allowedIndex++
            }

            var chunkJson = buildSyncChunkMessage(chunkIndex, chunkBlocked, chunkAllowed)
            while (utf8ByteSize(chunkJson) > maxChunkBytes) {
                if (chunkAllowed.isNotEmpty()) {
                    chunkAllowed.removeAt(chunkAllowed.lastIndex)
                    allowedIndex--
                } else if (chunkBlocked.isNotEmpty()) {
                    chunkBlocked.removeAt(chunkBlocked.lastIndex)
                    blockedIndex--
                } else {
                    throw IllegalArgumentException(
                        "filter_sync_chunk exceeds maxChunkBytes ($maxChunkBytes)"
                    )
                }
                if (chunkBlocked.isEmpty() && chunkAllowed.isEmpty()) {
                    throw IllegalArgumentException(
                        "Single domain entry exceeds maxChunkBytes ($maxChunkBytes)"
                    )
                }
                chunkJson = buildSyncChunkMessage(chunkIndex, chunkBlocked, chunkAllowed)
            }

            chunkMessages.add(chunkJson)
        }

        val totalChunks = chunkMessages.size
        val startMsg = buildSyncStartMessage(totalChunks)
        val commitMsg = buildSyncCommitMessage(totalChunks)
        require(utf8ByteSize(startMsg) <= maxChunkBytes) {
            "maxChunkBytes ($maxChunkBytes) is smaller than filter_sync_start header"
        }
        require(utf8ByteSize(commitMsg) <= maxChunkBytes) {
            "maxChunkBytes ($maxChunkBytes) is smaller than filter_sync_commit header"
        }

        return ArrayList<JSONObject>(totalChunks + 2).apply {
            add(startMsg)
            addAll(chunkMessages)
            add(commitMsg)
        }
    }

    fun parseStatsMessage(json: JSONObject): StatsUpdate? {
        if (json.optString(KEY_TYPE) != TYPE_STATS) {
            return null
        }
        val blockedCount = extractNonNegativeInt(json, KEY_BLOCKED_COUNT) ?: return null

        val topDomains = if (!json.has(KEY_TOP_DOMAINS) || json.isNull(KEY_TOP_DOMAINS)) {
            emptyList()
        } else {
            val array = json.opt(KEY_TOP_DOMAINS) as? JSONArray ?: return null
            val parsed = ArrayList<DomainCount>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val domain = (item.opt(KEY_DOMAIN) as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: continue
                val count = extractNonNegativeInt(item, KEY_COUNT) ?: continue
                parsed.add(DomainCount(domain = domain, count = count))
            }
            parsed
        }

        return StatsUpdate(
            blockedCount = blockedCount,
            topDomains = topDomains
        )
    }

    private fun buildSyncStartMessage(totalChunks: Int): JSONObject = JSONObject().apply {
        put(KEY_TYPE, TYPE_FILTER_SYNC_START)
        put(KEY_TOTAL_CHUNKS, totalChunks)
    }

    private fun buildSyncChunkMessage(
        index: Int,
        blocked: List<String>,
        allowed: List<String>
    ): JSONObject = JSONObject().apply {
        put(KEY_TYPE, TYPE_FILTER_SYNC_CHUNK)
        put(KEY_INDEX, index)
        put(KEY_BLOCKED, JSONArray(blocked))
        put(KEY_ALLOWED, JSONArray(allowed))
    }

    private fun buildSyncCommitMessage(totalChunks: Int): JSONObject = JSONObject().apply {
        put(KEY_TYPE, TYPE_FILTER_SYNC_COMMIT)
        put(KEY_TOTAL_CHUNKS, totalChunks)
    }

    private fun utf8ByteSize(json: JSONObject): Int =
        json.toString().toByteArray(Charsets.UTF_8).size

    private fun quotedUtf8ByteSize(value: String): Int =
        JSONObject.quote(value).toByteArray(Charsets.UTF_8).size

    private fun extractNonNegativeInt(json: JSONObject, key: String): Int? {
        if (!json.has(key) || json.isNull(key)) return null
        val intValue = when (val value = json.opt(key)) {
            is Int -> value
            is Long -> if (value in 0..Int.MAX_VALUE) value.toInt() else return null
            is Double -> {
                if (value.isFinite() && value >= 0.0 && value <= Int.MAX_VALUE && value % 1.0 == 0.0) {
                    value.toInt()
                } else {
                    return null
                }
            }
            else -> return null
        }
        return intValue.takeIf { it >= 0 }
    }
}
