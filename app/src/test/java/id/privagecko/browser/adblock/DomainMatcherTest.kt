package id.privagecko.browser.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainMatcherTest {

    @Test
    fun matchesExactAndSubdomains() {
        val matcher = DomainMatcher(
            blockedDomains = setOf("doubleclick.net"),
            allowedDomains = emptySet()
        )

        assertTrue(matcher.isBlocked("https://ad.doubleclick.net/pixel.js"))
        assertTrue(matcher.isBlocked("doubleclick.net"))
        assertFalse(matcher.isBlocked("notdoubleclick.net"))
    }

    @Test
    fun shouldNormalizeUppercasePortAndTrailingDot() {
        val matcher = DomainMatcher(
            blockedDomains = setOf("doubleclick.net"),
            allowedDomains = emptySet()
        )

        assertTrue(matcher.isBlocked("https://ADS.DOUBLECLICK.NET.:443/ad"))
    }

    @Test
    fun shouldRespectAllowlistOverBlockedParentDomain() {
        val matcher = DomainMatcher(
            blockedDomains = setOf("ads.example"),
            allowedDomains = setOf("ok.ads.example")
        )

        assertTrue(matcher.isBlocked("sub.ads.example"))
        assertFalse(matcher.isBlocked("https://cdn.ok.ads.example/app.js"))
        assertFalse(matcher.isBlocked("ok.ads.example"))
    }

    @Test
    fun allowlistParentOverridesBlockedSubdomain() {
        val matcher = DomainMatcher(
            blockedDomains = setOf("sub.ads.example"),
            allowedDomains = setOf("ads.example")
        )

        assertFalse(matcher.isBlocked("https://sub.ads.example/banner.js"))
    }

    @Test
    fun extractHostHandlesUrlsUserinfoQueriesAndInvalidInputs() {
        val matcher = DomainMatcher(
            blockedDomains = setOf("ads.example.com"),
            allowedDomains = emptySet()
        )

        assertEquals(
            "ads.example.com",
            matcher.extractHost("https://user:pass@ADS.Example.COM.:8443/path?q=hello world#frag")
        )
        assertEquals(
            "sub.ads.example.com",
            matcher.extractHost("sub.ads.example.com:8080/track?a=1")
        )
        assertEquals(
            "sub.ads.example.com",
            matcher.extractHost("//sub.ads.example.com/pixel.gif")
        )
        assertEquals(
            "ads.example.com",
            matcher.extractHost("ads.example.com?next=https://safe.example.com")
        )
        assertTrue(matcher.isBlocked("ads.example.com?next=https://safe.example.com"))

        assertNull(matcher.extractHost(""))
        assertNull(matcher.extractHost("https://"))
        assertNull(matcher.extractHost("https:///path"))
        assertNull(matcher.extractHost("https://user:pass@/path"))
        assertNull(matcher.extractHost("javascript:alert(1)"))
        assertNull(matcher.extractHost("about:blank"))
        assertNull(matcher.extractHost("mailto:user@ads.example.com"))
        assertNull(matcher.extractHost("file:///etc/passwd"))
        assertNull(matcher.extractHost("http://192.168.1.1:8080/login"))

        assertFalse(matcher.isBlocked("mailto:user@ads.example.com"))
        assertFalse(matcher.isBlocked("http://192.168.1.1:8080/login"))
    }
}
