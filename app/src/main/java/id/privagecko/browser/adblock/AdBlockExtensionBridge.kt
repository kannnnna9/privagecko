package id.privagecko.browser.adblock

import android.os.Handler
import android.os.Looper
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
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

class AdBlockExtensionBridge(
    private val runtime: GeckoRuntime,
    private val filterStore: FilterStore,
    private val onStats: (StatsUpdate) -> Unit
) {
    private val stateLock = Any()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
                val stillCurrent = synchronized(stateLock) { activePort === port }
                if (stillCurrent) {
                    onStats(stats)
                }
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

    fun installAndConnect(initialEnabled: Boolean) {
        val existingPort: WebExtension.Port?
        val alreadyInstallingOrInstalled: Boolean
        synchronized(stateLock) {
            currentEnabled = initialEnabled
            existingPort = activePort
            alreadyInstallingOrInstalled = installStarted
            if (!installStarted) {
                installStarted = true
            }
        }

        if (alreadyInstallingOrInstalled) {
            if (existingPort != null) {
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
            return
        }

        runOnMainThread {
            runtime.webExtensionController
                .ensureBuiltIn(EXTENSION_LOCATION, EXTENSION_ID)
                .then { ext ->
                    if (ext == null) {
                        GeckoResult.fromValue(null)
                    } else if (!ext.metaData.allowedInPrivateBrowsing) {
                        runtime.webExtensionController.setAllowedInPrivateBrowsing(ext, true)
                    } else {
                        GeckoResult.fromValue(ext)
                    }
                }
                .accept(
                    { ext ->
                        if (ext != null) {
                            ext.setMessageDelegate(messageDelegate, AdBlockProtocol.NATIVE_APP_ID)
                        } else {
                            synchronized(stateLock) {
                                installStarted = false
                            }
                        }
                    },
                    { _ ->
                        synchronized(stateLock) {
                            installStarted = false
                        }
                    }
                )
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

    fun syncStoredFilters() {
        synchronized(stateLock) {
            val port = activePort ?: return
            startAndLaunchFilterSyncLocked(port)
        }
    }

    private fun startAndLaunchFilterSyncLocked(port: WebExtension.Port) {
        syncGeneration += 1L
        val generation = syncGeneration
        syncJob?.cancel()

        val job = ioScope.launch(start = CoroutineStart.LAZY) {
            val stored = try {
                filterStore.loadOverride()
            } catch (_: Throwable) {
                null
            } ?: return@launch

            ensureActive()
            if (!isSyncValid(port, generation)) return@launch

            val messages = try {
                AdBlockProtocol.buildFilterSyncMessages(
                    blockedDomains = stored.blockedDomains,
                    allowedDomains = stored.allowedDomains
                )
            } catch (_: Throwable) {
                return@launch
            }

            ensureActive()
            if (!isSyncValid(port, generation) || messages.isEmpty()) return@launch

            mainHandler.post {
                deliverSyncMessages(port, generation, messages, index = 0)
            }
        }
        syncJob = job
        job.start()
    }

    private fun deliverSyncMessages(
        port: WebExtension.Port,
        generation: Long,
        messages: List<JSONObject>,
        index: Int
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
                deliverSyncMessages(port, generation, messages, nextIndex)
            }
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
