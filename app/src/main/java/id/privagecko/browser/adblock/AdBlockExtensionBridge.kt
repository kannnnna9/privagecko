package id.privagecko.browser.adblock

import android.os.Handler
import android.os.Looper
import androidx.annotation.UiThread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import org.mozilla.gecko.util.GeckoBundle
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

class AdBlockExtensionBridge(
    private val runtime: GeckoRuntime,
    private val filterStore: FilterStore,
    onStats: ((StatsUpdate) -> Unit)? = null
) {
    private val stateLock = Any()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var statsListener: ((StatsUpdate) -> Unit)? = onStats
    private var installStarted = false
    private var currentEnabled = true
    private var pendingResetStats = false
    private var activePort: WebExtension.Port? = null
    private var syncGeneration = 0L
    private var syncJob: Job? = null

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            val isCurrent = synchronized(stateLock) { activePort === port }
            if (!isCurrent) return

            val json = toJsonObject(message) ?: return
            val stats = AdBlockProtocol.parseStatsMessage(json) ?: return
            runOnMainThread {
                val listener = synchronized(stateLock) {
                    if (activePort === port) statsListener else null
                }
                listener?.invoke(stats)
            }
        }

        override fun onDisconnect(port: WebExtension.Port) {
            synchronized(stateLock) {
                if (activePort === port) {
                    activePort = null
                    syncGeneration += 1L
                    syncJob?.cancel()
                    syncJob = null
                }
            }
            port.setDelegate(null)
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            val previousPort: WebExtension.Port?
            val shouldResetStats: Boolean
            synchronized(stateLock) {
                previousPort = activePort?.takeIf { it !== port }
                activePort = port
                shouldResetStats = pendingResetStats
                pendingResetStats = false
                // Always sync any stored FilterStore override on connect; this also satisfies
                // any syncStoredFilters() call made before the native port connected.
                startAndLaunchFilterSyncLocked(port)
            }
            previousPort?.setDelegate(null)
            port.setDelegate(portDelegate)

            runOnMainThread {
                val shouldSend: Boolean
                val latestEnabled: Boolean
                synchronized(stateLock) {
                    shouldSend = activePort === port
                    latestEnabled = currentEnabled
                }
                if (shouldSend) {
                    safePostMessage(port, AdBlockProtocol.buildToggleMessage(latestEnabled))
                    if (shouldResetStats) {
                        safePostMessage(port, AdBlockProtocol.buildResetStatsMessage())
                    }
                }
            }
        }
    }

    fun setStatsListener(listener: ((StatsUpdate) -> Unit)?) {
        synchronized(stateLock) {
            statsListener = listener
        }
    }

    fun installAndConnect(initialEnabled: Boolean) {
        val shouldInstall = synchronized(stateLock) {
            if (installStarted) {
                false
            } else {
                installStarted = true
                currentEnabled = initialEnabled
                true
            }
        }
        if (!shouldInstall) {
            return
        }

        runOnMainThread {
            ensureBuiltInExtensionOnUiThread()
        }
    }

    @UiThread
    private fun ensureBuiltInExtensionOnUiThread() {
        runtime.webExtensionController
            .ensureBuiltIn(EXTENSION_LOCATION, EXTENSION_ID)
            .accept(
                { ext ->
                    mainHandler.post {
                        configureAndAttachExtensionOnUiThread(ext)
                    }
                },
                { _ ->
                    synchronized(stateLock) {
                        installStarted = false
                    }
                }
            )
    }

    @UiThread
    private fun configureAndAttachExtensionOnUiThread(ext: WebExtension?) {
        if (ext == null) {
            synchronized(stateLock) {
                installStarted = false
            }
            return
        }
        @Suppress("UNNECESSARY_SAFE_CALL", "SENSELESS_COMPARISON")
        val allowedInPrivate = ext.metaData?.allowedInPrivateBrowsing == true
        if (!allowedInPrivate) {
            runtime.webExtensionController
                .setAllowedInPrivateBrowsing(ext, true)
                .accept(
                    { updatedExt ->
                        mainHandler.post {
                            attachMessageDelegateOnUiThread(updatedExt)
                        }
                    },
                    { _ ->
                        synchronized(stateLock) {
                            installStarted = false
                        }
                    }
                )
        } else {
            attachMessageDelegateOnUiThread(ext)
        }
    }

    @UiThread
    private fun attachMessageDelegateOnUiThread(ext: WebExtension?) {
        if (ext != null) {
            ext.setMessageDelegate(messageDelegate, AdBlockProtocol.NATIVE_APP_ID)
        } else {
            synchronized(stateLock) {
                installStarted = false
            }
        }
    }

    fun isEnabled(): Boolean {
        return synchronized(stateLock) {
            currentEnabled
        }
    }

    fun setEnabled(enabled: Boolean) {
        val shouldPost: Boolean
        synchronized(stateLock) {
            currentEnabled = enabled
            shouldPost = activePort != null
        }
        if (shouldPost) {
            runOnMainThread {
                val port: WebExtension.Port?
                val latestEnabled: Boolean
                synchronized(stateLock) {
                    port = activePort
                    latestEnabled = currentEnabled
                }
                if (port != null) {
                    safePostMessage(port, AdBlockProtocol.buildToggleMessage(latestEnabled))
                }
            }
        }
    }

    fun resetStats() {
        val shouldPost: Boolean
        synchronized(stateLock) {
            if (activePort == null) {
                pendingResetStats = true
                shouldPost = false
            } else {
                pendingResetStats = false
                shouldPost = true
            }
        }
        if (shouldPost) {
            runOnMainThread {
                val port = synchronized(stateLock) {
                    val current = activePort
                    if (current == null) {
                        pendingResetStats = true
                    } else {
                        pendingResetStats = false
                    }
                    current
                }
                if (port != null) {
                    safePostMessage(port, AdBlockProtocol.buildResetStatsMessage())
                }
            }
        }
    }

    fun syncStoredFilters(onComplete: (() -> Unit)? = null) {
        val started = synchronized(stateLock) {
            val port = activePort
            if (port == null) {
                false
            } else {
                startAndLaunchFilterSyncLocked(port, onComplete)
                true
            }
        }
        if (!started && onComplete != null) {
            runOnMainThread(onComplete)
        }
    }

    private fun startAndLaunchFilterSyncLocked(
        port: WebExtension.Port,
        onComplete: (() -> Unit)? = null
    ) {
        syncGeneration += 1L
        val generation = syncGeneration
        syncJob?.cancel()

        val job = ioScope.launch(start = CoroutineStart.LAZY) {
            val stored = try {
                filterStore.loadOverride()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }

            ensureActive()
            if (!isSyncValid(port, generation)) return@launch

            if (stored == null) {
                invokeSyncCompletionIfValid(port, generation, onComplete)
                return@launch
            }

            val messages = try {
                AdBlockProtocol.buildFilterSyncMessages(
                    blockedDomains = stored.blockedDomains,
                    allowedDomains = stored.allowedDomains
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                invokeSyncCompletionIfValid(port, generation, onComplete)
                return@launch
            }

            ensureActive()
            if (!isSyncValid(port, generation)) return@launch

            if (messages.isEmpty()) {
                invokeSyncCompletionIfValid(port, generation, onComplete)
                return@launch
            }

            mainHandler.post {
                deliverSyncMessages(port, generation, messages, index = 0, onComplete = onComplete)
            }
        }
        syncJob = job
        job.start()
    }

    private fun invokeSyncCompletionIfValid(
        port: WebExtension.Port,
        generation: Long,
        onComplete: (() -> Unit)?
    ) {
        if (onComplete == null || !isSyncValid(port, generation)) {
            return
        }
        runOnMainThread {
            if (isSyncValid(port, generation)) {
                onComplete()
            }
        }
    }

    private fun deliverSyncMessages(
        port: WebExtension.Port,
        generation: Long,
        messages: List<JSONObject>,
        index: Int,
        onComplete: (() -> Unit)?
    ) {
        if (!isSyncValid(port, generation) || index >= messages.size) {
            return
        }
        if (!safePostMessage(port, messages[index])) {
            return
        }
        val nextIndex = index + 1
        if (nextIndex < messages.size) {
            mainHandler.post {
                deliverSyncMessages(port, generation, messages, nextIndex, onComplete)
            }
        } else {
            onComplete?.invoke()
        }
    }

    private fun isSyncValid(port: WebExtension.Port, generation: Long): Boolean {
        return synchronized(stateLock) {
            activePort === port && syncGeneration == generation
        }
    }

    private fun safePostMessage(port: WebExtension.Port, message: JSONObject): Boolean {
        return try {
            port.postMessage(message)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun toJsonObject(message: Any): JSONObject? = when (message) {
        is JSONObject -> message
        is GeckoBundle -> try {
            message.toJSONObject()
        } catch (_: JSONException) {
            null
        }
        is String -> try {
            JSONObject(message)
        } catch (_: JSONException) {
            null
        }
        else -> null
    }

    private fun runOnMainThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    companion object {
        const val EXTENSION_LOCATION = "resource://android/assets/adblock_ext/"
        const val EXTENSION_ID = "adblock@privagecko.browser"
    }
}
