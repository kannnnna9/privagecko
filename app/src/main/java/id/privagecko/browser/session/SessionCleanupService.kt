package id.privagecko.browser.session

import android.app.Service
import android.content.Intent
import android.os.IBinder

class SessionCleanupService : Service() {

    private val stateLock = Any()
    private var latestStartId: Int = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(stateLock) {
            latestStartId = startId
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val targetStartId = synchronized(stateLock) { latestStartId }
        GeckoRuntimeProvider.clearAllEphemeralData(applicationContext) {
            if (targetStartId != 0) {
                stopSelf(targetStartId)
            } else {
                val shouldStopUnstarted = synchronized(stateLock) { latestStartId == 0 }
                if (shouldStopUnstarted) {
                    stopSelf()
                }
            }
        }
    }
}
