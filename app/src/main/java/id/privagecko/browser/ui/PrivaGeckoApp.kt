package id.privagecko.browser.ui

import android.app.Application
import android.content.Context
import id.privagecko.browser.adblock.AdBlockExtensionBridge
import id.privagecko.browser.adblock.FilterStore
import id.privagecko.browser.session.GeckoRuntimeProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class PrivaGeckoApp : Application() {

    private val componentLock = Any()

    val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var filterStore: FilterStore? = null

    @Volatile
    private var adBlockBridge: AdBlockExtensionBridge? = null

    override fun onCreate() {
        super.onCreate()
        GeckoRuntimeProvider.clearAllEphemeralData(this)
    }

    fun getFilterStore(): FilterStore {
        filterStore?.let { return it }
        return synchronized(componentLock) {
            filterStore ?: FilterStore(File(applicationContext.filesDir, ADBLOCK_DIR)).also {
                filterStore = it
            }
        }
    }

    fun getAdBlockBridge(): AdBlockExtensionBridge {
        adBlockBridge?.let { return it }
        return synchronized(componentLock) {
            adBlockBridge ?: AdBlockExtensionBridge(
                runtime = GeckoRuntimeProvider.getOrCreate(applicationContext),
                filterStore = getFilterStore()
            ).also {
                adBlockBridge = it
            }
        }
    }

    companion object {
        private const val ADBLOCK_DIR = "adblock"

        fun adBlockBridge(context: Context): AdBlockExtensionBridge {
            val app = context.applicationContext as? PrivaGeckoApp
                ?: throw IllegalStateException("Application context must be PrivaGeckoApp")
            return app.getAdBlockBridge()
        }

        fun ioScope(context: Context): CoroutineScope {
            val app = context.applicationContext as? PrivaGeckoApp
                ?: throw IllegalStateException("Application context must be PrivaGeckoApp")
            return app.ioScope
        }
    }
}
