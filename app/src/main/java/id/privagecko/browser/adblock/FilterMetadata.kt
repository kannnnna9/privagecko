package id.privagecko.browser.adblock

import org.json.JSONException
import org.json.JSONObject

data class FilterMetadata(
    val domainCount: Int,
    val allowCount: Int,
    val updatedAtIso: String,
    val sourceLabel: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put(KEY_DOMAIN_COUNT, domainCount)
        put(KEY_ALLOW_COUNT, allowCount)
        put(KEY_UPDATED_AT_ISO, updatedAtIso)
        put(KEY_SOURCE_LABEL, sourceLabel)
    }

    companion object {
        private const val KEY_DOMAIN_COUNT = "domainCount"
        private const val KEY_ALLOW_COUNT = "allowCount"
        private const val KEY_UPDATED_AT_ISO = "updatedAtIso"
        private const val KEY_SOURCE_LABEL = "sourceLabel"

        fun fromJson(json: JSONObject): FilterMetadata? {
            val domainCount = extractNonNegativeInt(json, KEY_DOMAIN_COUNT) ?: return null
            val allowCount = extractNonNegativeInt(json, KEY_ALLOW_COUNT) ?: return null
            val updatedAtIso = extractNonBlankString(json, KEY_UPDATED_AT_ISO) ?: return null
            val sourceLabel = extractNonBlankString(json, KEY_SOURCE_LABEL) ?: return null
            return FilterMetadata(
                domainCount = domainCount,
                allowCount = allowCount,
                updatedAtIso = updatedAtIso,
                sourceLabel = sourceLabel
            )
        }

        fun fromJson(rawJson: String): FilterMetadata? {
            if (rawJson.isBlank()) return null
            return try {
                fromJson(JSONObject(rawJson))
            } catch (_: JSONException) {
                null
            }
        }

        private fun extractNonNegativeInt(json: JSONObject, key: String): Int? {
            if (!json.has(key) || json.isNull(key)) return null
            val intValue = when (val value = json.opt(key)) {
                is Int -> value
                is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else return null
                else -> return null
            }
            return intValue.takeIf { it >= 0 }
        }

        private fun extractNonBlankString(json: JSONObject, key: String): String? {
            if (!json.has(key) || json.isNull(key)) return null
            val value = json.opt(key) as? String ?: return null
            return value.takeIf { it.isNotBlank() }
        }
    }
}
