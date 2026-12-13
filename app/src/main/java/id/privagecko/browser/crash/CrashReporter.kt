package id.privagecko.browser.crash

import android.content.Context
import android.os.Process
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Installs a default uncaught-exception handler that stores a sanitized crash log locally
 * (see [CrashLogStore]) and then chains to the previously installed handler.
 * No data ever leaves the device. Must only be installed in the main process.
 */
object CrashReporter {

    private const val CRASH_DIR = "crash"
    private val installed = AtomicBoolean(false)

    fun store(context: Context): CrashLogStore =
        CrashLogStore(File(context.applicationContext.filesDir, CRASH_DIR))

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val store = store(appContext)
        val versionName = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
        }.getOrNull()
        val previous = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                store.write(
                    throwable = throwable,
                    nowMillis = System.currentTimeMillis(),
                    threadName = thread.name,
                    versionName = versionName
                )
            } catch (_: Throwable) {
                // Never let crash logging interfere with the original crash.
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
        }
    }

    /** Returns the pending crash log (if any) and deletes it. */
    fun consumePendingLog(context: Context): String? =
        runCatching { store(context).consume() }.getOrNull()
}
