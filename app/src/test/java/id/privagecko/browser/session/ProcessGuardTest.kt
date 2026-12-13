package id.privagecko.browser.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessGuardTest {

    private val pkg = "id.privagecko.browser"

    @Test
    fun mainProcessNameEqualsPackage_isMain() {
        assertTrue(ProcessGuard.isMainProcess("id.privagecko.browser", pkg))
    }

    @Test
    fun geckoTabProcess_isNotMain() {
        assertFalse(ProcessGuard.isMainProcess("id.privagecko.browser:tab_disable_art_image_0", pkg))
        assertFalse(ProcessGuard.isMainProcess("id.privagecko.browser:tab39", pkg))
    }

    @Test
    fun isolatedAndOtherGeckoChildProcesses_areNotMain() {
        val children = listOf(
            "id.privagecko.browser:isolatedTab_0",
            "id.privagecko.browser:isolatedTab_disable_art_image_12",
            "id.privagecko.browser:gpu_0",
            "id.privagecko.browser:rdd_0",
            "id.privagecko.browser:socket_0",
            "id.privagecko.browser:utility_0",
            "id.privagecko.browser:gmplugin_0",
            "id.privagecko.browser:media",
            "id.privagecko.browser:crashhelper_0",
            // isolated processes may report a synthetic/zygote-style name
            "id.privagecko.browser:isolatedTab_3:org.mozilla.gecko.process.GeckoChildProcessServices"
        )
        children.forEach { name ->
            assertFalse("expected non-main for $name", ProcessGuard.isMainProcess(name, pkg))
        }
    }

    @Test
    fun nullProcessName_isNotMain() {
        assertFalse(ProcessGuard.isMainProcess(null, pkg))
    }

    @Test
    fun blankProcessName_isNotMain() {
        assertFalse(ProcessGuard.isMainProcess("", pkg))
        assertFalse(ProcessGuard.isMainProcess("   ", pkg))
    }

    @Test
    fun surroundingWhitespaceAndNulsAreIgnored() {
        assertTrue(ProcessGuard.isMainProcess("id.privagecko.browser\u0000\u0000", pkg))
        assertTrue(ProcessGuard.isMainProcess(" id.privagecko.browser\n", pkg))
    }

    @Test
    fun prefixOrOtherPackage_isNotMain() {
        assertFalse(ProcessGuard.isMainProcess("id.privagecko.browserx", pkg))
        assertFalse(ProcessGuard.isMainProcess("id.privagecko", pkg))
        assertFalse(ProcessGuard.isMainProcess("com.other.app", pkg))
    }

    @Test
    fun blankPackageName_isNotMain() {
        assertFalse(ProcessGuard.isMainProcess("", ""))
    }

    @Test
    fun parseCmdline_trimsNulPadding() {
        val raw = "id.privagecko.browser:tab_0\u0000\u0000\u0000".toByteArray()
        assertTrue(ProcessGuard.parseCmdline(raw) == "id.privagecko.browser:tab_0")
        assertTrue(ProcessGuard.parseCmdline(ByteArray(0)) == null)
        assertTrue(ProcessGuard.parseCmdline("\u0000\u0000".toByteArray()) == null)
    }
}
