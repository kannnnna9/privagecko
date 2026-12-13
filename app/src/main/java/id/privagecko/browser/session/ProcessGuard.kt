package id.privagecko.browser.session

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File

/**
 * Detects whether the current process is the app's main (UI) process.
 *
 * GeckoView declares many child service processes in the merged manifest (`:tab_*`,
 * `:isolatedTab_*`, `:gpu_*`, `:rdd_*`, `:socket_*`, `:utility_*`, `:gmplugin_*`, `:media`,
 * `:crashhelper_*`). `Application.onCreate` runs in every one of them, so any parent-side
 * Gecko initialisation (e.g. `GeckoRuntime.create`) must be guarded by [isMainProcess],
 * otherwise the child process breaks and content crashes / the app force-closes.
 */
object ProcessGuard {

    /**
     * Pure check: true only when [processName] (trimmed of whitespace / NUL padding) equals
     * [packageName]. A null or blank name is treated as NOT the main process.
     */
    fun isMainProcess(processName: String?, packageName: String): Boolean {
        val name = processName?.trim { it.isWhitespace() || it == '\u0000' }
        if (name.isNullOrEmpty() || packageName.isBlank()) return false
        return name == packageName
    }

    /**
     * Android-facing check.
     *
     * Fallback policy when the process name cannot be determined at all: return **false**.
     * Rationale: mis-classifying a Gecko child process as "main" creates a parent
     * GeckoRuntime inside it and crashes it (the original force-close bug), whereas
     * mis-classifying the real main process as "child" is benign — the runtime is still
     * created lazily by the Activity/ViewModel, and ephemeral data is still cleared on exit
     * and by [SessionCleanupService]. In practice the name is always resolvable: API 28+
     * uses [Application.getProcessName] and API 26/27 reads `/proc/self/cmdline`.
     */
    fun isMainProcess(context: Context): Boolean {
        return isMainProcess(currentProcessName(context), context.packageName)
    }

    /**
     * Returns the current process name, or null if it cannot be determined.
     * Order: `Application.getProcessName()` (API 28+) → `/proc/self/cmdline` →
     * `ActivityManager.runningAppProcesses` matched by `Process.myPid()`.
     */
    fun currentProcessName(context: Context): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { Application.getProcessName() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }

        runCatching { parseCmdline(File("/proc/self/cmdline").readBytes()) }
            .getOrNull()
            ?.let { return it }

        return runCatching {
            val pid = Process.myPid()
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.runningAppProcesses
                ?.firstOrNull { it.pid == pid }
                ?.processName
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /** Parses `/proc/self/cmdline` content (NUL-separated, NUL-padded) into argv[0]. */
    internal fun parseCmdline(raw: ByteArray): String? {
        if (raw.isEmpty()) return null
        val end = raw.indexOf(0.toByte()).let { if (it < 0) raw.size else it }
        if (end == 0) return null
        return String(raw, 0, end, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }
}
