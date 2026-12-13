package id.privagecko.browser.crash

import java.io.File
import java.time.Instant

/**
 * Local-only crash log storage (never uploaded anywhere).
 *
 * Keeps at most one report (`last_crash.txt`) in [dir]. URL-like substrings are replaced
 * with `<url>` to avoid persisting browsing data, and the file is capped at [maxBytes].
 * [consume] returns the report once and always deletes it.
 */
class CrashLogStore(
    private val dir: File,
    private val maxBytes: Int = DEFAULT_MAX_BYTES
) {
    private val logFile: File get() = File(dir, FILE_NAME)
    private val tmpFile: File get() = File(dir, "$FILE_NAME.tmp")

    fun write(
        throwable: Throwable,
        nowMillis: Long,
        threadName: String = Thread.currentThread().name,
        versionName: String? = null
    ) {
        val trace = try {
            throwable.stackTraceToString()
        } catch (_: Throwable) {
            throwable.javaClass.name
        }
        val raw = buildString {
            append("PrivaGecko crash log\n")
            append("Time: ").append(Instant.ofEpochMilli(nowMillis).toString()).append('\n')
            append("Version: ").append(versionName ?: "unknown").append('\n')
            append("Thread: ").append(threadName).append('\n')
            append('\n')
            append(trace)
        }
        val bytes = capUtf8(sanitize(raw), maxBytes)

        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return
        val tmp = tmpFile
        tmp.writeBytes(bytes)
        val target = logFile
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }
    }

    /** Reads and deletes the pending log. Deletes the file even when reading fails. */
    fun consume(): String? {
        val file = logFile
        if (!file.exists()) {
            tmpFile.delete()
            return null
        }
        return try {
            file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { if (!file.delete()) file.deleteRecursively() }
            runCatching { tmpFile.delete() }
        }
    }

    companion object {
        const val FILE_NAME = "last_crash.txt"
        const val DEFAULT_MAX_BYTES = 32 * 1024
        private const val TRUNCATION_MARKER = "\n…[truncated]\n"
        private const val URL_PLACEHOLDER = "<url>"

        private val SCHEME_URL = Regex(
            "(?i)\\b(?:https?|file|about|content|data|javascript|resource|chrome|" +
                "moz-extension|blob|wss?|ftp|intent|view-source):[^\\s\"'<>]*"
        )
        private val WWW_URL = Regex("(?i)\\bwww\\.[^\\s\"'<>]+")

        fun sanitize(text: String): String {
            return text
                .replace(SCHEME_URL, URL_PLACEHOLDER)
                .replace(WWW_URL, URL_PLACEHOLDER)
        }

        internal fun capUtf8(text: String, maxBytes: Int): ByteArray {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size <= maxBytes) return bytes
            val marker = TRUNCATION_MARKER.toByteArray(Charsets.UTF_8)
            var keep = (maxBytes - marker.size).coerceAtLeast(0)
            // Do not cut in the middle of a multi-byte UTF-8 sequence.
            while (keep > 0 && (bytes[keep].toInt() and 0xC0) == 0x80) keep--
            val out = bytes.copyOf(keep) + marker
            return if (out.size <= maxBytes) out else out.copyOf(maxBytes)
        }
    }
}
