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
import id.privagecko.browser.session.PrivateContextAnchorCoordinator
import id.privagecko.browser.session.RecoveryDecision
import id.privagecko.browser.session.ScreenMode
import id.privagecko.browser.session.SessionInterruptionKind
import id.privagecko.browser.session.SessionRecoveryPolicy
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

enum class RecoveryToastKind {
    KILLED_RESTORED,
    KILLED_HOME,
    CRASHED_RELOADED,
    CRASHED_HOME
}

sealed class BrowserUiEvent {
    data class ShowExternalLinkDialog(val uri: String) : BrowserUiEvent()
    data class ShowExternalIntentDialog(
        val intentUri: String,
        val targetPackage: String?,
        val webFallbackUrl: String?
    ) : BrowserUiEvent()
    data class ShowDownloadHandoffDialog(val request: DownloadRequest) : BrowserUiEvent()
    data class AttachSession(val session: GeckoSession) : BrowserUiEvent()
    data object RecoverInterruptedSession : BrowserUiEvent()
}

class BrowserViewModel(
    private val app: PrivaGeckoApp,
    initialMetadata: FilterMetadata
) : ViewModel() {

    private data class PendingRecovery(
        val kind: SessionInterruptionKind,
        val wasBrowsing: Boolean,
        val url: String,
        val sessionState: GeckoSession.SessionState?
    )

    private val appContext = app.applicationContext
    private val filterStore: FilterStore = app.getFilterStore()
    private val bridge: AdBlockExtensionBridge = app.getAdBlockBridge()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recoveryPolicy = SessionRecoveryPolicy()

    val controller: BrowserController = BrowserController(initialMetadata)

    private val _uiEvents = Channel<BrowserUiEvent>(Channel.BUFFERED)
    val uiEvents: Flow<BrowserUiEvent> = _uiEvents.receiveAsFlow()

    var currentSession: GeckoSession? = null
        private set

    private var sessionCanGoBack = false
    private var sessionCanGoForward = false
    private var filterUpdateJob: Job? = null
    private var lastSessionState: GeckoSession.SessionState? = null
    private var pendingRecovery: PendingRecovery? = null

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            if (session !== currentSession) return
            reinforceSessionPriority(session)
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
            reinforceSessionPriority(session)
            controller.onPageStop(success)
        }

        override fun onSecurityChange(
            session: GeckoSession,
            securityInfo: GeckoSession.ProgressDelegate.SecurityInformation
        ) {
            if (session !== currentSession) return
            controller.onSecurityChange(securityInfo.isSecure)
        }

        override fun onSessionStateChange(
            session: GeckoSession,
            sessionState: GeckoSession.SessionState
        ) {
            if (session !== currentSession) return
            if (controller.state.value.screenMode == ScreenMode.BROWSING) {
                lastSessionState = sessionState
            }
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
            reinforceSessionPriority(session)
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
                is LoadAction.ConfirmExternalIntent -> {
                    _uiEvents.trySend(
                        BrowserUiEvent.ShowExternalIntentDialog(
                            intentUri = action.intentUri,
                            targetPackage = action.targetPackage,
                            webFallbackUrl = action.webFallbackUrl
                        )
                    )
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
                is LoadAction.ConfirmExternalIntent -> {
                    _uiEvents.trySend(
                        BrowserUiEvent.ShowExternalIntentDialog(
                            intentUri = action.intentUri,
                            targetPackage = action.targetPackage,
                            webFallbackUrl = action.webFallbackUrl
                        )
                    )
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
            handleSessionInterruption(session, SessionInterruptionKind.CRASHED)
        }

        override fun onKill(session: GeckoSession) {
            handleSessionInterruption(session, SessionInterruptionKind.KILLED)
        }
    }

    private val anchorContentDelegate = object : GeckoSession.ContentDelegate {
        override fun onCrash(session: GeckoSession) {
            mainHandler.post { anchorCoordinator.onAnchorInterrupted(session) }
        }

        override fun onKill(session: GeckoSession) {
            mainHandler.post { anchorCoordinator.onAnchorInterrupted(session) }
        }
    }

    private val anchorCoordinator: PrivateContextAnchorCoordinator<GeckoSession> =
        PrivateContextAnchorCoordinator(
            createAndOpenAnchor = {
                val settings = GeckoSessionSettings.Builder()
                    .usePrivateMode(true)
                    .useTrackingProtection(true)
                    .allowJavascript(false)
                    .suspendMediaWhenInactive(true)
                    .build()
                GeckoSession(settings).apply {
                    contentDelegate = anchorContentDelegate
                    open(GeckoRuntimeProvider.getOrCreate(appContext))
                    setActive(false)
                }
            },
            isAnchorOpen = { it.isOpen },
            reinforceAnchorPriority = { session ->
                if (session.isOpen) {
                    session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
                }
            },
            closeAnchor = { session ->
                session.contentDelegate = null
                if (session.isOpen) {
                    session.close()
                }
            }
        )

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
            existing.promptDelegate = null
            if (existing.isOpen) {
                existing.close()
            }
        }
    }

    fun closeAllSessions() {
        closeCurrentSession()
        anchorCoordinator.release()
    }

    fun onHostForegrounded() {
        if (controller.state.value.screenMode == ScreenMode.BROWSING) {
            reinforceSessionPriority(currentSession)
            anchorCoordinator.syncForScreenMode(ScreenMode.BROWSING)
        }
    }

    fun onHostBackgrounding() {
        if (controller.state.value.screenMode == ScreenMode.BROWSING) {
            val session = currentSession
            if (session != null && session.isOpen) {
                session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
                session.flushSessionState()
            }
            anchorCoordinator.reinforceIfOpen()
        }
    }

    fun isCurrentActiveSession(session: GeckoSession): Boolean {
        return session === currentSession && session.isOpen
    }

    fun submitNavigation(rawInput: String) {
        val resolvedUrl = controller.onSubmitInput(rawInput) ?: return
        pendingRecovery = null
        lastSessionState = null
        recoveryPolicy.reset()
        val previous = currentSession
        val session = getOrCreatePrivateSession()
        if (session !== previous) {
            // The previous session was closed (e.g. interruption pending); make sure the host
            // attaches the replacement instead of keeping a closed session.
            _uiEvents.trySend(BrowserUiEvent.AttachSession(session))
        }
        anchorCoordinator.syncForScreenMode(ScreenMode.BROWSING)
        reinforceSessionPriority(session)
        bridge.resetStats()
        session.loadUri(resolvedUrl)
    }

    fun loadInCurrentSession(url: String) {
        if (NavigationPolicy.evaluate(url) != LoadAction.AllowInSession) return
        val session = currentSession?.takeIf { it.isOpen } ?: return
        session.loadUri(url)
    }

    fun toggleAdBlockAndReload() {
        val enabled = controller.toggleAdBlock()
        bridge.setEnabled(enabled)
        if (controller.state.value.screenMode == ScreenMode.BROWSING) {
            currentSession?.reload()
        }
    }

    fun resetSession(): GeckoSession {
        pendingRecovery = null
        lastSessionState = null
        recoveryPolicy.reset()
        closeAllSessions()
        GeckoRuntimeProvider.clearAllEphemeralData(appContext)
        bridge.resetStats()
        controller.onResetSession()
        return createAndOpenPrivateSession()
    }

    fun returnToHome(): GeckoSession {
        pendingRecovery = null
        lastSessionState = null
        recoveryPolicy.reset()
        bridge.resetStats()
        closeAllSessions()
        return createAndOpenPrivateSession()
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

    /**
     * Executes any deferred session recovery once the hosting Activity is active in the
     * foreground, returning the kind of user-facing recovery toast to display (or null when
     * nothing was pending or recovery was silent on HOME).
     */
    fun executePendingRecoveryIfAny(onAttachSession: (GeckoSession) -> Unit): RecoveryToastKind? {
        val pending = pendingRecovery ?: return null
        pendingRecovery = null
        if (!pending.wasBrowsing) {
            lastSessionState = null
            closeAllSessions()
            val fresh = createAndOpenPrivateSession()
            onAttachSession(fresh)
            return null
        }

        val decision = recoveryPolicy.decide(
            kind = pending.kind,
            hasRecoverablePage = pending.url.isNotBlank(),
            nowMillis = System.currentTimeMillis()
        )
        return when (decision) {
            is RecoveryDecision.RestoreOrReload -> {
                val fresh = replaceWithFreshPrivateSession()
                anchorCoordinator.syncForScreenMode(ScreenMode.BROWSING)
                bridge.resetStats()
                controller.onSessionRecovering()
                onAttachSession(fresh)
                val savedState = pending.sessionState
                if (decision.preferStateRestore && savedState != null && savedState.isNotEmpty()) {
                    fresh.restoreState(savedState)
                } else {
                    fresh.loadUri(pending.url)
                }
                reinforceSessionPriority(fresh)
                if (pending.kind == SessionInterruptionKind.KILLED) {
                    RecoveryToastKind.KILLED_RESTORED
                } else {
                    RecoveryToastKind.CRASHED_RELOADED
                }
            }
            RecoveryDecision.FallbackToHome -> {
                lastSessionState = null
                closeAllSessions()
                val fresh = createAndOpenPrivateSession()
                bridge.resetStats()
                controller.onResetSession()
                controller.consumeToast()
                onAttachSession(fresh)
                if (pending.kind == SessionInterruptionKind.KILLED) {
                    RecoveryToastKind.KILLED_HOME
                } else {
                    RecoveryToastKind.CRASHED_HOME
                }
            }
        }
    }

    private fun reinforceSessionPriority(session: GeckoSession?) {
        if (session != null && session === currentSession && session.isOpen) {
            session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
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
        session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        currentSession = session
        return session
    }

    private fun handleSessionInterruption(
        crashedSession: GeckoSession,
        kind: SessionInterruptionKind
    ) {
        mainHandler.post {
            // GeckoView throws "Trying to display a view with invalid session" if it still
            // holds a closed session when (re)attached, so the host must release the crashed
            // session from its GeckoView BEFORE it is closed and replaced (UI thread).
            // Always offered to the host (it checks identity), even if already superseded.
            sessionDetachHandler?.invoke(crashedSession)
            if (currentSession !== crashedSession) return@post

            val snapshotState = controller.state.value
            val savedState = lastSessionState
            // Do not respawn a :tab child process while the app may be backgrounded; defer until
            // the foreground Activity collects RecoverInterruptedSession or recreates.
            // Intentionally keep the private-context anchor alive until foreground recovery so
            // Gecko does not drop private context count to 0 and wipe in-RAM cookies.
            closeCurrentSession()
            pendingRecovery = PendingRecovery(
                kind = kind,
                wasBrowsing = snapshotState.screenMode == ScreenMode.BROWSING,
                url = snapshotState.currentUrl,
                sessionState = savedState
            )
            _uiEvents.trySend(BrowserUiEvent.RecoverInterruptedSession)
        }
    }

    override fun onCleared() {
        pendingRecovery = null
        lastSessionState = null
        recoveryPolicy.reset()
        sessionDetachHandler = null
        bridge.setStatsListener(null)
        mainHandler.removeCallbacksAndMessages(null)
        closeAllSessions()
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
