package id.privagecko.browser.ui

import android.app.Application
import id.privagecko.browser.session.GeckoRuntimeProvider

class PrivaGeckoApp : Application() {

    override fun onCreate() {
        super.onCreate()
        GeckoRuntimeProvider.clearAllEphemeralData(this)
    }
}
