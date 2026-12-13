package id.privagecko.browser.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlResolverTest {

    @Test
    fun resolvesDomainsAndHttpUrlsDirectly() {
        assertEquals("https://contoh.id/a?b=1", UrlResolver.resolveInput("contoh.id/a?b=1"))
        assertEquals(
            "http://192.168.1.1:8080/login",
            UrlResolver.resolveInput("http://192.168.1.1:8080/login")
        )
        assertEquals(
            "http://Example.COM/Path?Q=1#Frag",
            UrlResolver.resolveInput("  HTTP://Example.COM/Path?Q=1#Frag  ")
        )
        assertEquals(
            "https://duckduckgo.com/?q=privasi",
            UrlResolver.resolveInput("https://duckduckgo.com/?q=privasi")
        )
        assertEquals("https://192.168.1.1:8080", UrlResolver.resolveInput("192.168.1.1:8080"))
        assertEquals("https://192.168.1.1", UrlResolver.resolveInput("192.168.1.1"))
        assertEquals("https://localhost:3000/api", UrlResolver.resolveInput("localhost:3000/api"))
        assertEquals("https://[::1]:8080/status", UrlResolver.resolveInput("[::1]:8080/status"))
        assertEquals("https://sub.contoh.co.id:8443/x", UrlResolver.resolveInput("sub.contoh.co.id:8443/x"))
        assertEquals("https://münchen.de", UrlResolver.resolveInput("münchen.de"))
    }

    @Test
    fun routesSearchQueriesAndDangerousSchemesToDuckDuckGo() {
        assertEquals(
            "https://duckduckgo.com/?q=berita+privasi",
            UrlResolver.resolveInput("berita privasi")
        )
        assertEquals(
            "https://duckduckgo.com/?q=privasi",
            UrlResolver.resolveInput("privasi")
        )
        assertEquals(
            "https://duckduckgo.com/?q=caf%C3%A9+jakarta",
            UrlResolver.resolveInput("café jakarta")
        )
        assertEquals(
            "https://duckduckgo.com/?q=kabar%E2%80%94terbaru",
            UrlResolver.resolveInput("kabar—terbaru")
        )
        assertEquals("https://duckduckgo.com/?q=3.14", UrlResolver.resolveInput("3.14"))
        assertEquals(
            "https://duckduckgo.com/?q=999.999.999.999",
            UrlResolver.resolveInput("999.999.999.999")
        )
        assertEquals("https://duckduckgo.com/?q=tcp%2Fip", UrlResolver.resolveInput("tcp/ip"))

        assertEquals(
            "https://duckduckgo.com/?q=javascript%3Aalert%281%29",
            UrlResolver.resolveInput("javascript:alert(1)")
        )
        assertEquals(
            "https://duckduckgo.com/?q=JAVASCRIPT%3Aalert%281%29",
            UrlResolver.resolveInput("JAVASCRIPT:alert(1)")
        )
        assertEquals(
            "https://duckduckgo.com/?q=javascript%3A%2F%2Fcomment%250aalert%281%29",
            UrlResolver.resolveInput("javascript://comment%0aalert(1)")
        )
        assertEquals(
            "https://duckduckgo.com/?q=file%3A%2F%2F%2Fetc%2Fpasswd",
            UrlResolver.resolveInput("file:///etc/passwd")
        )
        assertEquals(
            "https://duckduckgo.com/?q=data%3Atext%2Fhtml%2Chi",
            UrlResolver.resolveInput("data:text/html,hi")
        )
        assertEquals(
            "https://duckduckgo.com/?q=vbscript%3Amsgbox%281%29",
            UrlResolver.resolveInput("vbscript:msgbox(1)")
        )
        assertEquals(
            "https://duckduckgo.com/?q=intent%3A%2F%2Fopen%23Intent%3Bscheme%3Dapp%3Bend",
            UrlResolver.resolveInput("intent://open#Intent;scheme=app;end")
        )
        assertEquals(
            "https://duckduckgo.com/?q=about%3Aconfig",
            UrlResolver.resolveInput("about:config")
        )
        assertEquals(
            "https://duckduckgo.com/?q=https%3A%2F%2F",
            UrlResolver.resolveInput("https://")
        )
        assertEquals(
            "https://duckduckgo.com/?q=https%3A%2F%2Fjavascript%3Aalert%281%29",
            UrlResolver.resolveInput("https://javascript:alert(1)")
        )
        assertEquals("", UrlResolver.resolveInput("   "))
    }

    @Test
    fun extractsDisplayHostSafely() {
        assertEquals("www.contoh.id", UrlResolver.displayHost("https://www.contoh.id/a?b=1"))
        assertEquals("192.168.1.1", UrlResolver.displayHost("http://192.168.1.1:8080/login"))
        assertEquals(
            "evil.com",
            UrlResolver.displayHost("https://user:pass@google.com@evil.com:8443/login")
        )
        assertEquals("ads.example.com", UrlResolver.displayHost("https://ADS.EXAMPLE.COM./path"))
        assertEquals("[::1]", UrlResolver.displayHost("https://[::1]:8080/health"))
        assertEquals("münchen.de", UrlResolver.displayHost("https://münchen.de/info"))
        assertEquals("", UrlResolver.displayHost("about:blank"))
        assertEquals("", UrlResolver.displayHost("javascript:alert(1)"))
        assertEquals("", UrlResolver.displayHost(""))
    }
}
