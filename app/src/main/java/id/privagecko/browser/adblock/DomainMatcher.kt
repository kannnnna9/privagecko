package id.privagecko.browser.adblock

import java.util.Locale

class DomainMatcher(
    private val blockedDomains: Set<String>,
    private val allowedDomains: Set<String>
) {
    fun extractHost(hostOrUrl: String): String? {
        val trimmed = hostOrUrl.trim()
        if (trimmed.isEmpty()) return null

        val schemeDelimiterIdx = trimmed.indexOf("://")
        val firstDelimiterIdx = indexOfAuthorityEnd(trimmed)
        val rawHostAndPort = if (
            schemeDelimiterIdx >= 0 &&
            (firstDelimiterIdx < 0 || schemeDelimiterIdx < firstDelimiterIdx)
        ) {
            val scheme = trimmed.substring(0, schemeDelimiterIdx)
            if (scheme.isEmpty() || !scheme[0].isLetter() ||
                !scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }
            ) {
                return null
            }
            val schemeLower = scheme.lowercase(Locale.ROOT)
            if (schemeLower in NON_HOST_SCHEMES) {
                return null
            }
            stripAuthorityWithOptionalUserInfo(trimmed.substring(schemeDelimiterIdx + 3))
        } else if (trimmed.startsWith("//")) {
            stripAuthorityWithOptionalUserInfo(trimmed.substring(2))
        } else {
            extractAuthorityToken(trimmed)
        }

        if (rawHostAndPort.isEmpty()) return null
        return FilterListParser.normalizeHost(rawHostAndPort)
    }

    fun isBlocked(hostOrUrl: String): Boolean {
        val host = extractHost(hostOrUrl) ?: return false
        var matchedBlock = false
        var current: String? = host
        while (current != null) {
            if (current in allowedDomains) {
                return false
            }
            if (!matchedBlock && current in blockedDomains) {
                matchedBlock = true
            }
            val dotIndex = current.indexOf('.')
            current = if (dotIndex >= 0 && dotIndex + 1 < current.length) {
                current.substring(dotIndex + 1)
            } else {
                null
            }
        }
        return matchedBlock
    }

    private fun stripAuthorityWithOptionalUserInfo(afterScheme: String): String {
        val authority = extractAuthorityToken(afterScheme)
        val atIndex = authority.lastIndexOf('@')
        return if (atIndex >= 0) {
            authority.substring(atIndex + 1)
        } else {
            authority
        }
    }

    private fun extractAuthorityToken(input: String): String {
        val endIndex = indexOfAuthorityEnd(input)
        return if (endIndex >= 0) input.substring(0, endIndex) else input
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

    private companion object {
        val NON_HOST_SCHEMES = setOf("file", "data", "javascript", "about", "blob")
    }
}
