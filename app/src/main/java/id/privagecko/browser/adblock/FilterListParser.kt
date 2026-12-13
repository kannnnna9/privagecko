package id.privagecko.browser.adblock

import java.util.Collections
import java.util.Locale

data class ParsedFilterRules(
    val blockedDomains: Set<String>,
    val allowedDomains: Set<String>
)

object FilterListParser {
    private val ALLOW_RULE_RE = Regex("""^@@\|\|([a-zA-Z0-9.-]+)\^(\$[^/]+)?$""")
    private val BLOCK_RULE_RE = Regex("""^\|\|([a-zA-Z0-9.-]+)\^(\$[^/]+)?$""")
    private val LABEL_RE = Regex("""^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$""")
    private val ALLOWED_GLOBAL_MODIFIERS = setOf("third-party", "3p", "important", "match-case")

    fun normalizeHost(rawHost: String): String? {
        var host = rawHost.trim().lowercase(Locale.ROOT)
        if (host.isEmpty()) return null

        val colonIndex = host.indexOf(':')
        if (colonIndex >= 0) {
            val port = host.substring(colonIndex + 1)
            if (port.isEmpty() || !port.all { it in '0'..'9' }) {
                return null
            }
            host = host.substring(0, colonIndex)
        }

        host = host.removeSuffix(".")
        if (host.isEmpty() || host.length > 253) {
            return null
        }

        val labels = host.split('.')
        if (labels.size < 2) {
            return null
        }

        for (label in labels) {
            if (label.length !in 1..63 || !LABEL_RE.matches(label)) {
                return null
            }
        }

        if (labels.all { label -> label.all { it in '0'..'9' } }) {
            return null
        }

        return host
    }

    fun parse(lines: Sequence<String>): ParsedFilterRules {
        val blocked = LinkedHashSet<String>()
        val allowed = LinkedHashSet<String>()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("!") || line.startsWith("#") || line.startsWith("[")) {
                continue
            }

            val allowMatch = ALLOW_RULE_RE.matchEntire(line)
            if (allowMatch != null) {
                val rawModifiers = allowMatch.groupValues[2].ifEmpty { null }
                if (!hasSupportedModifiers(rawModifiers)) {
                    continue
                }
                val host = normalizeHost(allowMatch.groupValues[1])
                if (host != null) {
                    allowed.add(host)
                }
                continue
            }

            val blockMatch = BLOCK_RULE_RE.matchEntire(line)
            if (blockMatch != null) {
                val rawModifiers = blockMatch.groupValues[2].ifEmpty { null }
                if (!hasSupportedModifiers(rawModifiers)) {
                    continue
                }
                val host = normalizeHost(blockMatch.groupValues[1])
                if (host != null) {
                    blocked.add(host)
                }
            }
        }

        return ParsedFilterRules(
            blockedDomains = Collections.unmodifiableSet(blocked),
            allowedDomains = Collections.unmodifiableSet(allowed)
        )
    }

    fun parseText(text: String): ParsedFilterRules = parse(text.lineSequence())

    private fun hasSupportedModifiers(rawModifiers: String?): Boolean {
        if (rawModifiers == null) return true
        val spec = rawModifiers.removePrefix("$").trim()
        if (spec.isEmpty()) return false
        for (part in spec.split(',')) {
            val token = part.trim().lowercase(Locale.ROOT)
            if (token !in ALLOWED_GLOBAL_MODIFIERS) {
                return false
            }
        }
        return true
    }
}
