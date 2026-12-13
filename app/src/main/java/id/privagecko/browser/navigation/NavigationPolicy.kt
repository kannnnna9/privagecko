package id.privagecko.browser.navigation

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale

sealed class LoadAction {
    data object AllowInSession : LoadAction()
    data class LoadFallbackInSession(val url: String) : LoadAction()
    data class ConfirmExternalApp(val uri: String) : LoadAction()
    data object Block : LoadAction()
}

object NavigationPolicy {
    private const val INTENT_PREFIX = "intent:"
    private const val INTENT_FRAGMENT_MARKER = "#Intent;"
    private const val FALLBACK_PARAM_PREFIX = "S.browser_fallback_url="
    private const val ALT_FALLBACK_PARAM_PREFIX = "browser_fallback_url="

    fun evaluate(uri: String): LoadAction {
        val trimmed = uri.trim()
        if (trimmed.isEmpty() || containsControlCharacter(trimmed)) {
            return LoadAction.Block
        }

        if (isAboutBlank(trimmed)) {
            return LoadAction.AllowInSession
        }

        val colonIdx = trimmed.indexOf(':')
        if (colonIdx <= 0) {
            return LoadAction.Block
        }
        val scheme = trimmed.substring(0, colonIdx)
        if (!isValidScheme(scheme)) {
            return LoadAction.Block
        }

        return when (scheme.lowercase(Locale.ROOT)) {
            "http", "https" -> {
                if (isValidHttpUrl(trimmed)) {
                    LoadAction.AllowInSession
                } else {
                    LoadAction.Block
                }
            }
            "intent" -> {
                val fallback = extractSafeIntentFallback(trimmed)
                if (fallback != null) {
                    LoadAction.LoadFallbackInSession(fallback)
                } else {
                    LoadAction.Block
                }
            }
            "tel", "mailto" -> {
                val remainder = trimmed.substring(colonIdx + 1).trim()
                if (remainder.isEmpty()) {
                    LoadAction.Block
                } else {
                    LoadAction.ConfirmExternalApp(trimmed)
                }
            }
            else -> LoadAction.Block
        }
    }

    fun extractSafeIntentFallback(intentUri: String): String? {
        val trimmed = intentUri.trim()
        if (!trimmed.regionMatches(0, INTENT_PREFIX, 0, INTENT_PREFIX.length, ignoreCase = true)) {
            return null
        }

        val markerIdx = trimmed.indexOf(INTENT_FRAGMENT_MARKER)
        if (markerIdx < 0) return null

        val paramsSection = trimmed.substring(markerIdx + INTENT_FRAGMENT_MARKER.length)
        var primaryFallbackRaw: String? = null
        var altFallbackRaw: String? = null

        for (token in paramsSection.split(';')) {
            if (token == "end") break
            when {
                token.startsWith(FALLBACK_PARAM_PREFIX) -> {
                    primaryFallbackRaw = token.substring(FALLBACK_PARAM_PREFIX.length)
                }
                token.startsWith(ALT_FALLBACK_PARAM_PREFIX) -> {
                    altFallbackRaw = token.substring(ALT_FALLBACK_PARAM_PREFIX.length)
                }
            }
        }

        val rawFallback = primaryFallbackRaw ?: altFallbackRaw ?: return null
        val decoded = percentDecode(rawFallback, StandardCharsets.UTF_8)?.trim() ?: return null
        if (decoded.isEmpty() || containsControlCharacter(decoded)) {
            return null
        }
        if (!isValidHttpUrl(decoded)) {
            return null
        }

        val schemeIdx = decoded.indexOf("://")
        val normalizedScheme = decoded.substring(0, schemeIdx).lowercase(Locale.ROOT)
        return normalizedScheme + decoded.substring(schemeIdx)
    }

    private fun isAboutBlank(uri: String): Boolean {
        return uri.equals("about:blank", ignoreCase = true) ||
            uri.regionMatches(0, "about:blank#", 0, "about:blank#".length, ignoreCase = true)
    }

    private fun isValidScheme(scheme: String): Boolean {
        if (scheme.isEmpty() || !scheme[0].isLetter()) return false
        for (i in 1 until scheme.length) {
            val ch = scheme[i]
            if (!ch.isLetterOrDigit() && ch != '+' && ch != '-' && ch != '.') {
                return false
            }
        }
        return true
    }

    private fun isValidHttpUrl(url: String): Boolean {
        val schemeDelimIdx = url.indexOf("://")
        if (schemeDelimIdx <= 0) return false
        val schemeLower = url.substring(0, schemeDelimIdx).lowercase(Locale.ROOT)
        if (schemeLower != "http" && schemeLower != "https") return false
        val rest = url.substring(schemeDelimIdx + 3)
        val authority = extractAuthorityToken(rest)
        return UrlResolver.isValidExplicitHttpAuthority(authority)
    }

    private fun extractAuthorityToken(input: String): String {
        for (i in input.indices) {
            val ch = input[i]
            if (ch == '/' || ch == '?' || ch == '#') {
                return input.substring(0, i)
            }
        }
        return input
    }

    private fun containsControlCharacter(text: String): Boolean {
        for (ch in text) {
            if (ch.code < 0x20 || ch.code == 0x7F) {
                return true
            }
        }
        return false
    }
}

internal fun percentDecode(input: String, charset: Charset = StandardCharsets.UTF_8): String? {
    val out = ByteArrayOutputStream(input.length)
    var i = 0
    while (i < input.length) {
        val ch = input[i]
        if (ch == '%') {
            if (i + 2 >= input.length) return null
            val hi = hexDigitValue(input[i + 1])
            val lo = hexDigitValue(input[i + 2])
            if (hi < 0 || lo < 0) return null
            out.write((hi shl 4) or lo)
            i += 3
        } else {
            val bytes = ch.toString().toByteArray(charset)
            out.write(bytes, 0, bytes.size)
            i++
        }
    }
    return out.toString(charset.name())
}

private fun hexDigitValue(ch: Char): Int = when (ch) {
    in '0'..'9' -> ch - '0'
    in 'a'..'f' -> ch - 'a' + 10
    in 'A'..'F' -> ch - 'A' + 10
    else -> -1
}
