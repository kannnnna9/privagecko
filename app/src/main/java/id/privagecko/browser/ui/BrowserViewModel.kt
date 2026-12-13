package id.privagecko.browser.ui

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import id.privagecko.browser.adblock.AdBlockExtensionBridge
import id.privagecko.browser.adblock.FilterMetadata
import id.privagecko.browser.adblock.FilterStore
import id.privagecko.browser.adblock.FilterUpdater
import id.privagecko.browser.adblock.UpdateResult
import id.privagecko.browser.adblock.UrlConnectionFilterHttpClient
import id.privagecko.browser.navigation.DownloadHandoff
import id.privagecko.browser.navigation.DownloadRequest
import id.privagecko.browser.navigation.LoadAction
import id.privagecko.browser.navigation.NavigationPolicy
import id.privagecko.browser.session.BrowserController
import id.privagecko.browser.session.GeckoRuntimeProvider
import id.privagecko.browser.session.ScreenMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebResponse

sealed class BrowserUiEvent {
    data class ShowExternalLinkDialog(val uri: String) : BrowserUiEvent()
    data class ShowDownloadHandoffDialog(val request: DownloadRequest) : BrowserUiEvent()
    data class AttachRecoveredSession(val session: GeckoSession) : BrowserUiEvent()
}

class BrowserViewModel(
    private val app: PrivaGeckoApp,
    initialMetadata: FilterMetadata
) : ViewModel() {

    private val appContext = app.applicationContext
    private val filterStore: FilterStore = app.getFilterStore()
    private val bridge: AdBlockExtensionBridge = app.getAdBlockBridge()
    private val mainHandler = Handler(Looper.getMainLooper())

    val controller: BrowserController = BrowserController(initialMetadata)

    private val _uiEvents = Channel<BrowserUiEvent>(Channel.BUFFERED)
    val uiEvents: Flow<BrowserUiEvent> = _uiEvents.receiveAsFlow()

    var currentSession: GeckoSession? = null
        private set

    private var sessionCanGoBack = false
    private var sessionCanGoForward = false
    private var filterUpdateJob: Job? = null

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            if (session !== currentSession) return
            if (url.isNotBlank() && !isAboutBlank(url)) {
                bridge.resetStats()
            }
            controller.onPageStart(url)
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            if (session !== currentSession) return
            controller.onProgress(progress)
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            if (session !== currentSession) return
            controller.onPageStop(success)
        }

        override fun onSecurityChange(
            session: GeckoSession,
            securityInfo: GeckoSession.ProgressDelegate.SecurityInformation
        ) {
            if (session !== currentSession) return
            controller.onSecurityChange(securityInfo.isSecure)
        }
    }

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean
        ) {
            if (session !== currentSession) return
            if (!url.isNullOrBlank()) {
                controller.onLocationChange(url)
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            if (session !== currentSession) return
            sessionCanGoBack = canGoBack
            controller.onHistoryChange(sessionCanGoBack, sessionCanGoForward)
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            if (session !== currentSession) return
            sessionCanGoForward = canGoForward
            controller.onHistoryChange(sessionCanGoBack, sessionCanGoForward)
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest
        ): GeckoResult<AllowOrDeny> {
            if (session !== currentSession) {
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            return when (val action = NavigationPolicy.evaluate(request.uri)) {
                is LoadAction.AllowInSession -> GeckoResult.fromValue(AllowOrDeny.ALLOW)
                is LoadAction.LoadFallbackInSession -> {
                    mainHandler.post {
                        if (currentSession === session && session.isOpen) {
                            session.loadUri(action.url)
                        }
                    }
                    GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                is LoadAction.ConfirmExternalApp -> {
                    _uiEvents.trySend(BrowserUiEvent.ShowExternalLinkDialog(action.uri))
                    GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                is LoadAction.Block -> GeckoResult.fromValue(AllowOrDeny.DENY)
            }
        }

        override fun onNewSession(
            session: GeckoSession,
            uri: String
        ): GeckoResult<GeckoSession>? {
            if (session !== currentSession) {
                return GeckoResult.fromValue(null)
            }
            when (val action = NavigationPolicy.evaluate(uri)) {
                is LoadAction.AllowInSession -> {
                    if (uri.isNotBlank() && !isAboutBlank(uri)) {
                        mainHandler.post {
                            if (currentSession === session && session.isOpen) {
                                session.loadUri(uri)
                            }
                        }
                    }
                }
                is LoadAction.LoadFallbackInSession -> {
                    mainHandler.post {
                        if (currentSession === session && session.isOpen) {
                            session.loadUri(action.url)
                        }
                    }
                }
                is LoadAction.ConfirmExternalApp -> {
                    _uiEvents.trySend(BrowserUiEvent.ShowExternalLinkDialog(action.uri))
                }
                is LoadAction.Block -> Unit
            }
            return GeckoResult.fromValue(null)
        }
    }

    private val permissionDelegate = object : GeckoSession.PermissionDelegate {
        override fun onAndroidPermissionsRequest(
            session: GeckoSession,
            permissions: Array<out String>?,
            callback: GeckoSession.PermissionDelegate.Callback
        ) {
            callback.reject()
        }

        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission
        ): GeckoResult<Int> {
            return GeckoResult.fromValue(
                GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
            )
        }

        override fun onMediaPermissionRequest(
            session: GeckoSession,
            uri: String,
            video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            callback: GeckoSession.PermissionDelegate.MediaCallback
        ) {
            callback.reject()
        }
    }

    private val contentDelegate = object : GeckoSession.ContentDelegate {
        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            val bodyStream = response.body
            if (bodyStream != null) {
                PrivaGeckoApp.ioScope(appContext).launch {
                    runCatching { bodyStream.close() }
                }
            }
            if (session !== currentSession) return

            val contentDisposition = response.headers.getHeaderIgnoreCase("content-disposition")
            val contentType = response.headers.getHeaderIgnoreCase("content-type")
            val downloadRequest = DownloadHandoff.fromResponse(
                uri = response.uri,
                contentDisposition = contentDisposition,
                contentType = contentType
            )
            _uiEvents.trySend(BrowserUiEvent.ShowDownloadHandoffDialog(downloadRequest))
        }

        override fun onCrash(session: GeckoSession) {
            handleSessionInterruption(session)
        }

        override fun onKill(session: GeckoSession) {
            handleSessionInterruption(session)
        }
    }

    init {
        if (controller.state.value.isAdBlockEnabled != bridge.isEnabled()) {
            controller.toggleAdBlock()
        }
        bridge.setStatsListener { stats ->
            controller.onStatsUpdate(stats)
        }
        bridge.installAndConnect(controller.state.value.isAdBlockEnabled)
    }

    /**
     * Set by the hosting Activity (UI thread). Invoked on the UI thread with a session that is
     * about to be closed because its content process crashed or was killed, so the host can
     * `GeckoView.releaseSession()` it first. Cleared by the host in onDestroy.
     */
    var sessionDetachHandler: ((GeckoSession) -> Unit)? = null

    fun getOrCreatePrivateSession(): GeckoSession {
        currentSession?.let { existing ->
            if (existing.isOpen) {
                return existing
            }
            // Stale (e.g. crashed while no Activity was attached): drop delegates first.
            closeCurrentSession()
        }
        return createAndOpenPrivateSession()
    }

    fun replaceWithFreshPrivateSession(): GeckoSession {
        closeCurrentSession()
        return createAndOpenPrivateSession()
    }

    fun closeCurrentSession() {
        val existing = currentSession
        currentSession = null
        sessionCanGoBack = false
        sessionCanGoForward = false
        if (existing != null) {
            existing.progressDelegate = null
            existing.navigationDelegate = null
            existing.permissionDelegate = null
            existing.contentDelegate = null
            if (existing.isOpen) {
                existing.close()
            }
        }
    }

    fun isCurrentActiveSession(session: GeckoSession): Boolean {
        return session === currentSession && session.isOpen
    }

    fun submitNavigation(rawInput: String) {
        val resolvedUrl = controller.onSubmitInput(rawInput) ?: return
        val previous = currentSession
        val session = getOrCreatePrivateSession()
        if (session !== previous) {
            // The previous session was closed (e.g. content crash not yet handled); make sure
            // the host attaches the replacement instead of keeping the closed one.
            _uiEvents.trySend(BrowserUiEvent.AttachRecoveredSession(session))
        }
        bridge.resetStats()
        session.loadUri(resolvedUrl)
    }

    fun toggleAdBlockAndReload() {
        val enabled = controller.toggleAdBlock()
        bridge.setEnabled(enabled)
        if (controller.state.value.screenMode == ScreenMode.BROWSING) {
            currentSession?.reload()
        }
    }

    fun resetSession(): GeckoSession {
        val fresh = replaceWithFreshPrivateSession()
        GeckoRuntimeProvider.clearAllEphemeralData(appContext)
        bridge.resetStats()
        controller.onResetSession()
        return fresh
    }

    fun returnToHome(): GeckoSession {
        bridge.resetStats()
        return replaceWithFreshPrivateSession()
    }

    fun launchOnlineFilterUpdate() {
        if (controller.state.value.isUpdatingFilters || filterUpdateJob?.isActive == true) {
            return
        }
        controller.onStartFilterUpdate()
        filterUpdateJob = viewModelScope.launch {
            try {
                val updater = FilterUpdater(
                    store = filterStore,
                    httpClient = UrlConnectionFilterHttpClient()
                )
                val result = updater.updateFromOfficialSources()
                controller.onFinishFilterUpdate(result)
                if (result is UpdateResult.Success) {
                    bridge.syncStoredFilters {
                        currentSession
                            ?.takeIf { it.isOpen && controller.state.value.screenMode == ScreenMode.BROWSING }
                            ?.reload()
                    }
                }
            } finally {
                filterUpdateJob = null
            }
        }
    }

    private fun createAndOpenPrivateSession(): GeckoSession {
        sessionCanGoBack = false
        sessionCanGoForward = false
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(true)
            .useTrackingProtection(true)
            .build()
        val session = GeckoSession(settings).apply {
            progressDelegate = this@BrowserViewModel.progressDelegate
            navigationDelegate = this@BrowserViewModel.navigationDelegate
            permissionDelegate = this@BrowserViewModel.permissionDelegate
            contentDelegate = this@BrowserViewModel.contentDelegate
        }
        val runtime = GeckoRuntimeProvider.getOrCreate(appContext)
        session.open(runtime)
        currentSession = session
        return session
    }

    private fun handleSessionInterruption(crashedSession: GeckoSession) {
        mainHandler.post {
            // GeckoView throws "Trying to display a view with invalid session" if it still
            // holds a closed session when (re)attached, so the host must release the crashed
            // session from its GeckoView BEFORE it is closed and replaced (UI thread).
            // Always offered to the host (it checks identity), even if already superseded.
            sessionDetachHandler?.invoke(crashedSession)
            if (currentSession !== crashedSession) return@post
            val fresh = replaceWithFreshPrivateSession()
            bridge.resetStats()
            controller.onResetSession()
            controller.consumeToast()
            _uiEvents.trySend(BrowserUiEvent.AttachRecoveredSession(fresh))
        }
    }

    override fun onCleared() {
        sessionDetachHandler = null
        bridge.setStatsListener(null)
        mainHandler.removeCallbacksAndMessages(null)
        closeCurrentSession()
        _uiEvents.close()
        super.onCleared()
    }

    private fun isAboutBlank(url: String): Boolean {
        return url.equals("about:blank", ignoreCase = true) ||
            url.regionMatches(0, "about:blank#", 0, "about:blank#".length, ignoreCase = true)
    }

    private fun Map<String, String>.getHeaderIgnoreCase(target: String): String? {
        this[target]?.let { return it }
        return entries.firstOrNull { it.key.equals(target, ignoreCase = true) }?.value
    }

    companion object {
        fun factory(
            application: PrivaGeckoApp,
            initialMetadata: FilterMetadata
        ): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    if (modelClass.isAssignableFrom(BrowserViewModel::class.java)) {
                        return BrowserViewModel(application, initialMetadata) as T
                    }
                    throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
                }
            }
        }
    }
}
