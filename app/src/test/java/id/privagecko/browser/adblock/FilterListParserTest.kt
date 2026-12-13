package id.privagecko.browser.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilterListParserTest {

    @Test
    fun parsesBlockAndAllowRulesIgnoringCommentsCosmeticAndPathRules() {
        val raw = """
            ! header
            ||ADS.Example.com^
            ||trk.net^${'$'}third-party
            @@||safe.ads.example^
            ##.ad
            ||example.org/ads.js^
        """.trimIndent()

        val parsed = FilterListParser.parseText(raw)

        assertEquals(setOf("ads.example.com", "trk.net"), parsed.blockedDomains)
        assertEquals(setOf("safe.ads.example"), parsed.allowedDomains)
    }

    @Test
    fun rejectsInvalidHostnamesAndEmptyLines() {
        assertNull(FilterListParser.normalizeHost(""))
        assertNull(FilterListParser.normalizeHost("   "))
        assertNull(FilterListParser.normalizeHost("localhost"))
        assertNull(FilterListParser.normalizeHost("bad host.com"))
        assertNull(FilterListParser.normalizeHost("*.wildcard.com"))
        assertNull(FilterListParser.normalizeHost("-leading.example.com"))
        assertNull(FilterListParser.normalizeHost("trailing-.example.com"))
        assertNull(FilterListParser.normalizeHost("double..dot.com"))
        assertNull(FilterListParser.normalizeHost("trailing.double.dot.com.."))
        assertNull(FilterListParser.normalizeHost(".leading.dot.com"))
        assertNull(FilterListParser.normalizeHost("under_score.example.com"))
        assertNull(FilterListParser.normalizeHost("example.com:"))
        assertNull(FilterListParser.normalizeHost("example.com:abc"))
        assertNull(FilterListParser.normalizeHost("example.com:80:443"))
        assertNull(FilterListParser.normalizeHost("192.168.1.1"))
        assertNull(FilterListParser.normalizeHost("103.179.189.35:443"))
        assertNull(FilterListParser.normalizeHost("${"a".repeat(64)}.com"))
        assertNull(FilterListParser.normalizeHost("${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(58)}.com"))

        assertEquals("ads.example.com", FilterListParser.normalizeHost("  ADS.Example.COM.:443  "))
        assertEquals("123.example.com", FilterListParser.normalizeHost("123.example.com"))
        val maxLabel = "a".repeat(63)
        assertEquals("$maxLabel.com", FilterListParser.normalizeHost("$maxLabel.com"))
        val maxTotal = "${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(57)}.com"
        assertEquals(253, maxTotal.length)
        assertEquals(maxTotal, FilterListParser.normalizeHost(maxTotal))

        val parsed = FilterListParser.parseText(
            """
            
               
            ||localhost^
            ||*.wildcard.com^
            ||bad_host.example.com^
            ||192.168.1.1^
            ||-bad.example.com^
            ||valid.example.net.^
            """.trimIndent()
        )
        assertEquals(setOf("valid.example.net"), parsed.blockedDomains)
        assertEquals(emptySet<String>(), parsed.allowedDomains)
    }

    @Test
    fun ignoresBadfilterDomainScopedAndCosmeticModifiersWhileKeepingGlobalModifiers() {
        val raw = """
            ||global3p.com^${'$'}3p
            ||case.net^${'$'}MATCH-CASE,Important
            ||pl.ua^${'$'}badfilter
            ||pages.dev^${'$'}script,domain=example.co.id
            ||admarketplace.net^${'$'}popup,third-party
            ||lockerimage.com^${'$'}all
            ||dns-rewrite.example^${'$'}dnsrewrite=1.2.3.4
            ||deny-allow.example^${'$'}denyallow=ok.deny-allow.example
            ||empty-mod.example^${'$'}
            ||space-mod.example^${'$'} 
            ||trailing-comma.example^${'$'}3p,
            @@||exoclick.com^${'$'}domain=pemersatufun.site
            @@||poweredby.jads.co^${'$'}script,subdocument,domain=video.pemersatu.org
            @@||digitalponsel.com^${'$'}elemhide
            @@||novelgo.id^${'$'}generichide
            @@||spec.id^${'$'}specifichide
            @@||doc.id^${'$'}document
            @@||ads.id^${'$'}~third-party
            @@||bad-allow.example^${'$'}badfilter
            @@||global-allow.example^${'$'}important,3p
        """.trimIndent()

        val parsed = FilterListParser.parseText(raw)

        assertEquals(setOf("global3p.com", "case.net"), parsed.blockedDomains)
        assertEquals(setOf("global-allow.example"), parsed.allowedDomains)
    }

    @Test
    fun parsesSequenceWithHeadersCommentsDuplicatesAndCrLf() {
        val lines = sequenceOf(
            "[Adblock Plus 2.0]\r",
            "! Title: Sample",
            "# Hash comment",
            "||DUP.Example.org^\r",
            "||dup.example.org^",
            "||example.org^/ads.js",
            "@@||OK.Example.org.^"
        )

        val parsed = FilterListParser.parse(lines)

        assertEquals(setOf("dup.example.org"), parsed.blockedDomains)
        assertEquals(setOf("ok.example.org"), parsed.allowedDomains)
    }
}
