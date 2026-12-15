package id.privagecko.browser.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationPolicyTest {

    @Test
    fun allowsHttpHttpsAndAboutBlankInSession() {
        assertEquals(LoadAction.AllowInSession, NavigationPolicy.evaluate("https://duckduckgo.com/"))
        assertEquals(
            LoadAction.AllowInSession,
            NavigationPolicy.evaluate("http://192.168.1.1:8080/login")
        )
        assertEquals(
            LoadAction.AllowInSession,
            NavigationPolicy.evaluate("HTTPS://Contoh.ID/path?q=1")
        )
        assertEquals(LoadAction.AllowInSession, NavigationPolicy.evaluate("about:blank"))
        assertEquals(LoadAction.AllowInSession, NavigationPolicy.evaluate("  ABOUT:BLANK  "))
    }

    @Test
    fun rejectsUnsafeIntentFallbackAndAllowsHttpFallback() {
        assertEquals(
            LoadAction.LoadFallbackInSession("https://example.com/page"),
            NavigationPolicy.evaluate(
                "intent://open#Intent;S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fpage;end"
            )
        )
        assertEquals(
            LoadAction.LoadFallbackInSession("http://example.com/page?a=1&b=2"),
            NavigationPolicy.evaluate(
                "intent://open#Intent;scheme=app;S.browser_fallback_url=http%3A%2F%2Fexample.com%2Fpage%3Fa%3D1%26b%3D2;end"
            )
        )
        assertEquals(
            LoadAction.LoadFallbackInSession("https://example.com/ok"),
            NavigationPolicy.evaluate(
                "INTENT://open#Intent;S.browser_fallback_url=HTTPS%3A%2F%2Fexample.com%2Fok;end"
            )
        )

        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate(
                "intent://open#Intent;S.browser_fallback_url=javascript%3Aalert(1);end"
            )
        )
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate(
                "intent://open#Intent;S.browser_fallback_url=file%3A%2F%2F%2Fetc%2Fpasswd;end"
            )
        )
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate(
                "intent://open#Intent;S.browser_fallback_url=data%3Atext%2Fhtml%2Chi;end"
            )
        )
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate(
                "intent://open#Intent;S.browser_fallback_url=intent%3A%2F%2Fnested;end"
            )
        )
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate("intent://open#Intent;scheme=app;end")
        )
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate(
                "intent://open?S.browser_fallback_url=https%3A%2F%2Fevil.com#Intent;scheme=app;end"
            )
        )

        assertEquals(
            "https://example.com/page",
            NavigationPolicy.extractSafeIntentFallback(
                "intent://open#Intent;S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fpage;end"
            )
        )
        assertNull(
            NavigationPolicy.extractSafeIntentFallback(
                "intent://open#Intent;S.browser_fallback_url=javascript%3Aalert(1);end"
            )
        )
        assertNull(
            NavigationPolicy.extractSafeIntentFallback(
                "intent://open#Intent;S.browser_fallback_url=file%3A%2F%2F%2Fetc%2Fpasswd;end"
            )
        )
    }

    @Test
    fun requiresConfirmationForTelAndMailto() {
        assertEquals(
            LoadAction.ConfirmExternalApp("mailto:user@example.com"),
            NavigationPolicy.evaluate("mailto:user@example.com")
        )
        assertEquals(
            LoadAction.ConfirmExternalApp("tel:+628123"),
            NavigationPolicy.evaluate("tel:+628123")
        )
        assertEquals(
            LoadAction.ConfirmExternalApp("TEL:08123456"),
            NavigationPolicy.evaluate("  TEL:08123456  ")
        )
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("mailto:"))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("tel:   "))
    }

    @Test
    fun blocksDangerousAndUnsupportedSchemes() {
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate(""))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("   "))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("javascript:alert(1)"))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("file:///etc/passwd"))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("data:text/html,<script>alert(1)</script>"))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("blob:https://example.com/123"))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("about:config"))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("market://details?id=com.example"))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("content://com.example/file"))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("http://"))
        assertEquals(LoadAction.Block, NavigationPolicy.evaluate("https:///etc/passwd"))
    }

    @Test
    fun confirmsSafeExternalIntentWithPackageAndReconstructsWebFallback() {
        val googleVerifyIntent =
            "intent://accounts.google.com/devicephoneverification/begin?hl=id&flow=browser&plt=abc&dsh=S1:2" +
                "#Intent;package=com.google.android.gms;action=android.intent.action.VIEW;" +
                "component=com.google.android.gms/.auth.aang.impl.deeplink.DeepLinkActivity;scheme=https;end;"
        val normalizedExpected = googleVerifyIntent.removeSuffix(";")

        assertEquals(
            LoadAction.ConfirmExternalIntent(
                intentUri = normalizedExpected,
                targetPackage = "com.google.android.gms",
                webFallbackUrl = "https://accounts.google.com/devicephoneverification/begin?hl=id&flow=browser&plt=abc&dsh=S1:2"
            ),
            NavigationPolicy.evaluate(googleVerifyIntent)
        )

        val whatsappIntent = "intent://send?phone=62812#Intent;package=com.whatsapp;scheme=whatsapp;end"
        assertEquals(
            LoadAction.ConfirmExternalIntent(
                intentUri = whatsappIntent,
                targetPackage = "com.whatsapp",
                webFallbackUrl = null
            ),
            NavigationPolicy.evaluate(whatsappIntent)
        )
    }

    @Test
    fun loadsHttpsIntentWithoutPackageDirectlyAsFallbackAndBlocksDangerousIntents() {
        assertEquals(
            LoadAction.LoadFallbackInSession("https://example.com/path?a=1"),
            NavigationPolicy.evaluate("intent://example.com/path?a=1#Intent;scheme=https;end")
        )

        // Unsafe explicit browser_fallback_url must still block even when package & scheme=https exist
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate(
                "intent://example.com/path#Intent;package=com.example.app;scheme=https;S.browser_fallback_url=javascript%3Aalert(1);end"
            )
        )
        // Disallowed actions
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate(
                "intent://example.com#Intent;package=com.example.app;action=android.intent.action.DELETE;scheme=https;end"
            )
        )
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate(
                "intent://12345#Intent;package=com.example.dialer;action=android.intent.action.CALL;scheme=tel;end"
            )
        )
        // Dangerous schemes
        for (scheme in listOf("file", "content", "javascript", "data", "blob", "about", "intent", "android-app", "chrome", "resource", "moz-extension")) {
            assertEquals(
                "Expected Block for scheme=$scheme",
                LoadAction.Block,
                NavigationPolicy.evaluate("intent://host/path#Intent;package=com.example.app;scheme=$scheme;end")
            )
        }
        // Invalid package names
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate("intent://example.com#Intent;package=invalidpkg;scheme=https;end")
        )
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate("intent://example.com#Intent;package=com.bad/name;scheme=https;end")
        )
        // Invalid authority for scheme=https
        assertEquals(
            LoadAction.Block,
            NavigationPolicy.evaluate("intent:///etc/passwd#Intent;package=com.example.app;scheme=https;end")
        )
    }
}
