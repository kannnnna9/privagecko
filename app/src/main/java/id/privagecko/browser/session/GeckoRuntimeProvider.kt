package id.privagecko.browser.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.StorageController

object GeckoRuntimeProvider {

    @Volatile
    private var runtime: GeckoRuntime? = null
    private val lock = Any()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun getOrCreate(context: Context): GeckoRuntime {
        runtime?.let { return it }
        synchronized(lock) {
            runtime?.let { return it }
            check(Looper.myLooper() == Looper.getMainLooper()) {
                "GeckoRuntimeProvider.getOrCreate must be called on the main thread for initialization"
            }

            val appContext = context.applicationContext
            val contentBlocking = ContentBlocking.Settings.Builder()
                .antiTracking(ContentBlocking.AntiTracking.STRICT)
                .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
                .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                .cookieBehaviorPrivateMode(
                    ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS
                )
                .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
                .build()

            val settings = GeckoRuntimeSettings.Builder()
                .contentBlocking(contentBlocking)
                .consoleOutput(false)
                .javaScriptEnabled(true)
                .build()

            return GeckoRuntime.create(appContext, settings).also { created ->
                runtime = created
            }
        }
    }

    fun clearAllEphemeralData(context: Context, onComplete: (() -> Unit)? = null) {
        val appContext = context.applicationContext
        runOnMainThread {
            val notifyComplete = {
                if (onComplete != null) {
                    runOnMainThread { onComplete() }
                }
            }
            try {
                getOrCreate(appContext)
                    .storageController
                    .clearData(StorageController.ClearFlags.ALL)
                    .accept(
                        { _ -> notifyComplete() },
                        { _ -> notifyComplete() }
                    )
            } catch (_: Throwable) {
                notifyComplete()
            }
        }
    }

    private fun runOnMainThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }
}
