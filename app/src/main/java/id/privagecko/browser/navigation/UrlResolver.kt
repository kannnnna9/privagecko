package id.privagecko.browser.navigation

import java.net.IDN
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

object UrlResolver {
    private const val DUCKDUCKGO_SEARCH_PREFIX = "https://duckduckgo.com/?q="
    private val ASCII_LABEL_REGEX = Regex("^[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?$")
    private val TLD_REGEX = Regex("^(?:[a-zA-Z]{2,63}|xn--[a-zA-Z0-9-]{2,59})$")
    private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

    fun resolveInput(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.any { it.isWhitespace() }) {
            return buildSearchUrl(trimmed)
        }

        val schemeDelimiterIdx = trimmed.indexOf("://")
        val firstDelimiterIdx = indexOfAuthorityEnd(trimmed)
        if (schemeDelimiterIdx >= 0 && (firstDelimiterIdx < 0 || schemeDelimiterIdx < firstDelimiterIdx)) {
            val schemeLower = trimmed.substring(0, schemeDelimiterIdx).lowercase(Locale.ROOT)
            if (schemeLower != "http" && schemeLower != "https") {
                return buildSearchUrl(trimmed)
            }
            val rest = trimmed.substring(schemeDelimiterIdx + 3)
            val authority = extractAuthorityToken(rest)
            if (!isValidExplicitHttpAuthority(authority)) {
                return buildSearchUrl(trimmed)
            }
            return "$schemeLower://$rest"
        }

        val authorityCandidate = extractAuthorityToken(trimmed)
        if (!isValidSchemelessAuthority(authorityCandidate)) {
            return buildSearchUrl(trimmed)
        }
        return "https://$trimmed"
    }

    fun displayHost(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""

        val schemeDelimiterIdx = trimmed.indexOf("://")
        val firstDelimiterIdx = indexOfAuthorityEnd(trimmed)
        val authority = if (schemeDelimiterIdx >= 0 && (firstDelimiterIdx < 0 || schemeDelimiterIdx < firstDelimiterIdx)) {
            val schemeLower = trimmed.substring(0, schemeDelimiterIdx).lowercase(Locale.ROOT)
            if (schemeLower != "http" && schemeLower != "https") {
                return ""
            }
            extractAuthorityToken(trimmed.substring(schemeDelimiterIdx + 3))
        } else {
            val candidate = extractAuthorityToken(trimmed)
            // If it contains a colon not starting an IPv6 bracket and not a valid host:port, treat as non-HTTP scheme (e.g., about:blank, javascript:...).
            if (!candidate.startsWith("[") && candidate.contains(':')) {
                val colonIdx = candidate.indexOf(':')
                val portPart = candidate.substring(colonIdx + 1)
                if (!isValidPort(portPart)) {
                    return ""
                }
            }
            candidate
        }

        return extractNormalizedHostFromAuthority(authority) ?: ""
    }

    internal fun isValidExplicitHttpAuthority(authority: String): Boolean {
        if (authority.isEmpty()) return false
        val atIdx = authority.lastIndexOf('@')
        val hostPort = if (atIdx >= 0) {
            val userInfo = authority.substring(0, atIdx)
            if (userInfo.isEmpty()) return false
            authority.substring(atIdx + 1)
        } else {
            authority
        }
        return validateHostAndOptionalPort(
            hostPort = hostPort,
            allowSingleLabelHost = true,
            requirePortForLocalhost = false
        )
    }

    private fun isValidSchemelessAuthority(authority: String): Boolean {
        if (authority.isEmpty() || authority.contains('@')) return false
        return validateHostAndOptionalPort(
            hostPort = authority,
            allowSingleLabelHost = false,
            requirePortForLocalhost = true
        )
    }

    private fun extractNormalizedHostFromAuthority(authority: String): String? {
        if (authority.isEmpty()) return null
        val atIdx = authority.lastIndexOf('@')
        val hostPort = if (atIdx >= 0) {
            val userInfo = authority.substring(0, atIdx)
            if (userInfo.isEmpty()) return null
            authority.substring(atIdx + 1)
        } else {
            authority
        }
        if (hostPort.isEmpty()) return null

        if (hostPort.startsWith("[")) {
            val closingBracket = hostPort.indexOf(']')
            if (closingBracket <= 1) return null
            val bracketedHost = hostPort.substring(0, closingBracket + 1)
            val suffix = hostPort.substring(closingBracket + 1)
            if (suffix.isNotEmpty() && (!suffix.startsWith(":") || !isValidPort(suffix.substring(1)))) {
                return null
            }
            return if (isValidIpv6Authority(bracketedHost)) {
                bracketedHost.lowercase(Locale.ROOT)
            } else {
                null
            }
        }

        val colonIdx = hostPort.indexOf(':')
        val rawHost = if (colonIdx >= 0) {
            if (hostPort.indexOf(':', colonIdx + 1) >= 0) return null
            val portPart = hostPort.substring(colonIdx + 1)
            if (!isValidPort(portPart)) return null
            hostPort.substring(0, colonIdx)
        } else {
            hostPort
        }

        val cleanedHost = rawHost.removeSuffix(".").lowercase(Locale.ROOT)
        if (cleanedHost.isEmpty()) return null
        val valid = isValidIpv4(cleanedHost) || isValidHostname(cleanedHost, allowSingleLabelHost = true)
        return if (valid) cleanedHost else null
    }

    private fun validateHostAndOptionalPort(
        hostPort: String,
        allowSingleLabelHost: Boolean,
        requirePortForLocalhost: Boolean
    ): Boolean {
        if (hostPort.isEmpty()) return false

        if (hostPort.startsWith("[")) {
            val closingBracket = hostPort.indexOf(']')
            if (closingBracket <= 1) return false
            val bracketedHost = hostPort.substring(0, closingBracket + 1)
            val suffix = hostPort.substring(closingBracket + 1)
            if (suffix.isNotEmpty()) {
                if (!suffix.startsWith(":") || !isValidPort(suffix.substring(1))) {
                    return false
                }
            }
            return isValidIpv6Authority(bracketedHost)
        }

        val colonIdx = hostPort.indexOf(':')
        val hasPort: Boolean
        val host: String
        if (colonIdx >= 0) {
            if (hostPort.indexOf(':', colonIdx + 1) >= 0) return false
            val portPart = hostPort.substring(colonIdx + 1)
            if (!isValidPort(portPart)) return false
            host = hostPort.substring(0, colonIdx)
            hasPort = true
        } else {
            host = hostPort
            hasPort = false
        }

        if (host.isEmpty()) return false
        if (host.equals("localhost", ignoreCase = true)) {
            return !requirePortForLocalhost || hasPort
        }
        if (isValidIpv4(host)) return true
        return isValidHostname(host, allowSingleLabelHost = allowSingleLabelHost)
    }

    private fun isValidIpv6Authority(bracketedHost: String): Boolean {
        if (!bracketedHost.startsWith("[") || !bracketedHost.endsWith("]")) return false
        val inner = bracketedHost.substring(1, bracketedHost.length - 1)
        if (!inner.contains(':')) return false
        return try {
            val parsed = URI("http://$bracketedHost")
            parsed.host != null
        } catch (_: Exception) {
            false
        }
    }

    private fun isValidIpv4(host: String): Boolean {
        val match = IPV4_REGEX.matchEntire(host) ?: return false
        for (i in 1..4) {
            val octet = match.groupValues[i].toIntOrNull() ?: return false
            if (octet !in 0..255) return false
        }
        return true
    }

    private fun isValidHostname(host: String, allowSingleLabelHost: Boolean): Boolean {
        val trimmedTrailingDot = if (host.endsWith(".") && !host.endsWith("..")) {
            host.dropLast(1)
        } else {
            host
        }
        if (trimmedTrailingDot.isEmpty() || trimmedTrailingDot.startsWith(".") || trimmedTrailingDot.contains("..")) {
            return false
        }

        val asciiHost = try {
            IDN.toASCII(trimmedTrailingDot, IDN.USE_STD3_ASCII_RULES)
        } catch (_: IllegalArgumentException) {
            return false
        }

        if (asciiHost.isEmpty() || asciiHost.length > 253) return false
        val labels = asciiHost.split('.')
        if (labels.size == 1) {
            if (!allowSingleLabelHost) return false
            val label = labels[0]
            return label.length in 1..63 && ASCII_LABEL_REGEX.matches(label) && !label.all { it.isDigit() }
        }

        for (label in labels) {
            if (label.length !in 1..63 || !ASCII_LABEL_REGEX.matches(label)) {
                return false
            }
        }
        val tld = labels.last()
        return TLD_REGEX.matches(tld)
    }

    private fun isValidPort(portPart: String): Boolean {
        if (portPart.isEmpty() || portPart.length > 5 || !portPart.all { it in '0'..'9' }) {
            return false
        }
        val port = portPart.toIntOrNull() ?: return false
        return port in 1..65535
    }

    private fun extractAuthorityToken(input: String): String {
        val endIdx = indexOfAuthorityEnd(input)
        return if (endIdx >= 0) input.substring(0, endIdx) else input
    }

    private fun indexOfAuthorityEnd(input: String): Int {
        for (i in input.indices) {
            val ch = input[i]
            if (ch == '/' || ch == '?' || ch == '#') {
                return i
            }
        }
        return -1
    }

    private fun buildSearchUrl(query: String): String {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        return "$DUCKDUCKGO_SEARCH_PREFIX$encoded"
    }
}
