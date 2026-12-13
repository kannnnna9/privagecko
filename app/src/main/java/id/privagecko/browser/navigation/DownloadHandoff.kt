package id.privagecko.browser.navigation

import java.net.URI
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale

data class DownloadRequest(
    val url: String,
    val filename: String,
    val mimeType: String?
)

object DownloadHandoff {
    private const val DEFAULT_FILENAME = "unduhan"
    private val CONSECUTIVE_DOTS_REGEX = Regex("\\.{2,}")
    private val EXTENSION_REGEX = Regex("^[a-zA-Z0-9]{1,10}$")

    fun fromResponse(
        uri: String,
        contentDisposition: String?,
        contentType: String?
    ): DownloadRequest {
        val cleanUrl = uri.trim()
        val mime = normalizeMimeType(contentType)
        val filename = extractFromContentDisposition(contentDisposition)
            ?: extractFromUrl(cleanUrl)
            ?: DEFAULT_FILENAME
        return DownloadRequest(
            url = cleanUrl,
            filename = filename,
            mimeType = mime
        )
    }

    private fun normalizeMimeType(contentType: String?): String? {
        if (contentType.isNullOrBlank()) return null
        val semicolonIdx = contentType.indexOf(';')
        val baseType = (if (semicolonIdx >= 0) contentType.substring(0, semicolonIdx) else contentType)
            .trim()
            .lowercase(Locale.ROOT)
        return baseType.takeIf { it.isNotEmpty() }
    }

    private fun extractFromContentDisposition(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        val params = splitHeaderParameters(contentDisposition)

        // RFC 6266 / RFC 5987: prefer filename* over filename.
        var standardFilename: String? = null
        for (rawParam in params) {
            val eqIdx = rawParam.indexOf('=')
            if (eqIdx <= 0) continue
            val name = rawParam.substring(0, eqIdx).trim().lowercase(Locale.ROOT)
            val rawValue = rawParam.substring(eqIdx + 1).trim()
            when (name) {
                "filename*" -> {
                    val decoded = decodeRfc5987Value(rawValue)
                    val sanitized = decoded?.let(::sanitizeFilename)
                    if (sanitized != null) return sanitized
                }
                "filename" -> {
                    if (standardFilename == null) {
                        val unquoted = unquoteHeaderValue(rawValue)
                        standardFilename = sanitizeFilename(unquoted)
                    }
                }
            }
        }
        return standardFilename
    }

    private fun decodeRfc5987Value(rawValue: String): String? {
        val unquoted = unquoteHeaderValue(rawValue)
        val firstQuote = unquoted.indexOf('\'')
        if (firstQuote < 0) return null
        val secondQuote = unquoted.indexOf('\'', firstQuote + 1)
        if (secondQuote < 0) return null

        val charsetName = unquoted.substring(0, firstQuote).trim()
        val encodedPart = unquoted.substring(secondQuote + 1)
        val charset = try {
            if (charsetName.isEmpty()) StandardCharsets.UTF_8 else Charset.forName(charsetName)
        } catch (_: Exception) {
            StandardCharsets.UTF_8
        }
        return percentDecode(encodedPart, charset)
    }

    private fun extractFromUrl(url: String): String? {
        if (url.isEmpty()) return null
        val rawPath = try {
            URI.create(url).rawPath ?: ""
        } catch (_: Exception) {
            extractRawPathFallback(url)
        }
        if (rawPath.isEmpty() || rawPath.endsWith('/')) return null

        val lastSlash = rawPath.lastIndexOf('/')
        val rawSegment = if (lastSlash >= 0) rawPath.substring(lastSlash + 1) else rawPath
        if (rawSegment.isEmpty()) return null

        val decodedSegment = percentDecode(rawSegment, StandardCharsets.UTF_8) ?: rawSegment
        val sanitized = sanitizeFilename(decodedSegment) ?: return null
        return if (hasFileExtension(sanitized)) sanitized else null
    }

    private fun extractRawPathFallback(url: String): String {
        val schemeDelimIdx = url.indexOf("://")
        val afterScheme = if (schemeDelimIdx >= 0) {
            val rest = url.substring(schemeDelimIdx + 3)
            val slashIdx = rest.indexOf('/')
            if (slashIdx >= 0) rest.substring(slashIdx) else ""
        } else {
            url
        }
        val queryOrFrag = afterScheme.indexOfAny(charArrayOf('?', '#'))
        return if (queryOrFrag >= 0) afterScheme.substring(0, queryOrFrag) else afterScheme
    }

    private fun hasFileExtension(filename: String): Boolean {
        val lastDot = filename.lastIndexOf('.')
        if (lastDot <= 0 || lastDot >= filename.length - 1) return false
        val ext = filename.substring(lastDot + 1)
        return EXTENSION_REGEX.matches(ext)
    }

    private fun sanitizeFilename(raw: String): String? {
        val withoutControls = buildString(raw.length) {
            for (ch in raw) {
                if (ch.code >= 0x20 && ch.code != 0x7F) {
                    append(ch)
                }
            }
        }.trim()
        if (withoutControls.isEmpty()) return null
        if (withoutControls.endsWith('/') || withoutControls.endsWith('\\')) {
            return null
        }

        val lastSeparatorIdx = maxOf(
            withoutControls.lastIndexOf('/'),
            withoutControls.lastIndexOf('\\')
        )
        val baseName = if (lastSeparatorIdx >= 0) {
            withoutControls.substring(lastSeparatorIdx + 1)
        } else {
            withoutControls
        }.trim()

        if (baseName.isEmpty() || baseName == "." || baseName == "..") {
            return null
        }

        val collapsedDots = baseName.replace(CONSECUTIVE_DOTS_REGEX, ".").trim()
        if (collapsedDots.isEmpty() || collapsedDots == ".") {
            return null
        }
        return collapsedDots
    }

    private fun splitHeaderParameters(header: String): List<String> {
        val parts = ArrayList<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < header.length) {
            val ch = header[i]
            when {
                ch == '"' -> {
                    inQuotes = !inQuotes
                    current.append(ch)
                }
                ch == '\\' && inQuotes && i + 1 < header.length &&
                    (header[i + 1] == '"' || header[i + 1] == '\\') -> {
                    current.append(ch).append(header[i + 1])
                    i++
                }
                ch == ';' && !inQuotes -> {
                    parts.add(current.toString().trim())
                    current.clear()
                }
                else -> current.append(ch)
            }
            i++
        }
        if (current.isNotEmpty()) {
            parts.add(current.toString().trim())
        }
        return parts
    }

    private fun unquoteHeaderValue(value: String): String {
        val trimmed = value.trim()
        if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
            val inner = trimmed.substring(1, trimmed.length - 1)
            return inner.replace("\\\"", "\"")
        }
        return trimmed
    }
}
