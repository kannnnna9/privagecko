package id.privagecko.browser.crash

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashLogStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newStore(maxBytes: Int = CrashLogStore.DEFAULT_MAX_BYTES): Pair<CrashLogStore, File> {
        val dir = File(tmp.root, "crash")
        return CrashLogStore(dir, maxBytes) to dir
    }

    @Test
    fun consumeWithoutCrash_returnsNull() {
        val (store, _) = newStore()
        assertNull(store.consume())
    }

    @Test
    fun writeThenConsume_returnsLogOnceAndDeletesFile() {
        val (store, dir) = newStore()
        val error = IllegalStateException("boom")
        store.write(error, nowMillis = 0L, threadName = "main", versionName = "0.1.0")

        val file = File(dir, CrashLogStore.FILE_NAME)
        assertTrue(file.isFile)

        val log = store.consume()
        assertNotNull(log)
        log!!
        assertTrue(log.contains("1970-01-01T00:00:00Z"))
        assertTrue(log.contains("0.1.0"))
        assertTrue(log.contains("main"))
        assertTrue(log.contains("java.lang.IllegalStateException: boom"))
        assertTrue(log.contains("CrashLogStoreTest"))

        assertFalse(file.exists())
        assertNull(store.consume())
    }

    @Test
    fun write_includesCauseChain() {
        val (store, _) = newStore()
        store.write(RuntimeException("outer", IllegalArgumentException("inner")), 0L, "t")
        val log = store.consume()!!
        assertTrue(log.contains("Caused by: java.lang.IllegalArgumentException: inner"))
    }

    @Test
    fun write_overwritesPreviousCrash() {
        val (store, _) = newStore()
        store.write(RuntimeException("first"), 0L, "t")
        store.write(RuntimeException("second"), 1L, "t")
        val log = store.consume()!!
        assertTrue(log.contains("second"))
        assertFalse(log.contains("first"))
    }

    @Test
    fun write_sanitizesUrls() {
        val (store, _) = newStore()
        val msg = "failed https://secret.example.com/path?q=token and http://a.b/c " +
            "file:///data/user/0/x about:blank content://media/1 moz-extension://abc/x.js " +
            "javascript:alert(1) blob:https://x.y/123 www.private-site.org/page"
        store.write(RuntimeException(msg), 0L, "t")
        val log = store.consume()!!
        listOf(
            "secret.example.com", "token", "a.b/c", "/data/user/0/x", "about:blank",
            "media/1", "moz-extension", "alert(1)", "x.y/123", "private-site.org"
        ).forEach { leaked ->
            assertFalse("leaked '$leaked' in:\n$log", log.contains(leaked))
        }
        assertTrue(log.contains("failed <url> and <url>"))
    }

    @Test
    fun sanitize_keepsStackFramesIntact() {
        val text = "at org.mozilla.geckoview.GeckoView.onAttachedToWindow(GeckoView.java:123)"
        assertEquals(text, CrashLogStore.sanitize(text))
    }

    @Test
    fun write_capsFileSize() {
        val (store, dir) = newStore(maxBytes = 4096)
        store.write(RuntimeException("x".repeat(100_000)), 0L, "t")
        val file = File(dir, CrashLogStore.FILE_NAME)
        assertTrue("size=${file.length()}", file.length() <= 4096)
        val log = store.consume()!!
        assertTrue(log.contains("RuntimeException"))
    }

    @Test
    fun defaultCap_isAbout32KB() {
        val (store, dir) = newStore()
        store.write(RuntimeException("é".repeat(100_000)), 0L, "t")
        val file = File(dir, CrashLogStore.FILE_NAME)
        assertTrue("size=${file.length()}", file.length() <= 32 * 1024)
    }

    @Test
    fun consume_deletesFileEvenIfUnreadable() {
        val (store, dir) = newStore()
        dir.mkdirs()
        // A directory in place of the log file makes reading fail.
        val bogus = File(dir, CrashLogStore.FILE_NAME)
        bogus.mkdirs()
        assertNull(store.consume())
        assertFalse(bogus.exists())
    }
}
