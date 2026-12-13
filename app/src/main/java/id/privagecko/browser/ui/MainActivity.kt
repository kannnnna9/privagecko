package id.privagecko.browser.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import id.privagecko.browser.R
import id.privagecko.browser.adblock.AdBlockExtensionBridge
import id.privagecko.browser.adblock.DomainCount
import id.privagecko.browser.adblock.FilterMetadata
import id.privagecko.browser.adblock.FilterStore
import id.privagecko.browser.adblock.FilterUpdater
import id.privagecko.browser.adblock.UpdateResult
import id.privagecko.browser.adblock.UrlConnectionFilterHttpClient
import id.privagecko.browser.databinding.ActivityMainBinding
import id.privagecko.browser.navigation.DownloadHandoff
import id.privagecko.browser.navigation.DownloadRequest
import id.privagecko.browser.navigation.LoadAction
import id.privagecko.browser.navigation.NavigationPolicy
import id.privagecko.browser.session.BackOutcome
import id.privagecko.browser.session.BrowserController
import id.privagecko.browser.session.BrowserUiState
import id.privagecko.browser.session.GeckoRuntimeProvider
import id.privagecko.browser.session.ScreenMode
import id.privagecko.browser.session.SessionCleanupService
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebResponse

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var filterStore: FilterStore
    private lateinit var bridge: AdBlockExtensionBridge
    private lateinit var controller: BrowserController
    private lateinit var blockedDomainsAdapter: BlockedDomainsAdapter

    private val mainHandler = Handler(Looper.getMainLooper())
    private val indonesianLocale = Locale.forLanguageTag("id-ID")
    private val numberFormatter by lazy { NumberFormat.getIntegerInstance(indonesianLocale) }
    private val dateFormatter by lazy {
        DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm", indonesianLocale)
            .withZone(ZoneId.systemDefault())
    }

    private var currentSession: GeckoSession? = null
    private var sessionCanGoBack = false
    private var sessionCanGoForward = false
    private var isEditingAddress = false
    private var isBindingPanelSwitch = false
    private var cleanupDispatchedOnFinish = false
    private var lastSubmittedDomains: List<DomainCount>? = null
    private var activeToast: Toast? = null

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
                    mainHandler.post {
                        if (currentSession === session) {
                            showExternalLinkConfirmation(action.uri)
                        }
                    }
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
                    mainHandler.post {
                        if (currentSession === session) {
                            showExternalLinkConfirmation(action.uri)
                        }
                    }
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
                lifecycleScope.launch(Dispatchers.IO) {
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
            mainHandler.post {
                if (currentSession === session) {
                    showDownloadHandoffDialog(downloadRequest)
                }
            }
        }

        override fun onCrash(session: GeckoSession) {
            handleSessionInterruption(session)
        }

        override fun onKill(session: GeckoSession) {
            handleSessionInterruption(session)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        configureSystemBarsAppearance()
        applyWindowInsets()

        binding.geckoView.isSaveEnabled = false
        binding.geckoView.autofillEnabled = false
        startService(Intent(this, SessionCleanupService::class.java))

        val app = application as PrivaGeckoApp
        filterStore = app.getFilterStore()
        bridge = PrivaGeckoApp.adBlockBridge(this)

        val initialMetadata = filterStore.readMetadata(readBundledFilterMetadata())
        controller = BrowserController(initialMetadata)
        if (controller.state.value.isAdBlockEnabled != bridge.isEnabled()) {
            controller.toggleAdBlock()
        }
        bridge.setStatsListener { stats ->
            controller.onStatsUpdate(stats)
        }
        bridge.installAndConnect(controller.state.value.isAdBlockEnabled)

        setupRecyclerView()
        setupListeners()
        setupBackNavigation()
        createAndAttachPrivateSession()
        observeUiState()
    }

    override fun onDestroy() {
        bridge.setStatsListener(null)
        mainHandler.removeCallbacksAndMessages(null)
        releaseAndCloseCurrentSession()
        if (isFinishing && !cleanupDispatchedOnFinish) {
            cleanupDispatchedOnFinish = true
            stopService(Intent(this, SessionCleanupService::class.java))
            GeckoRuntimeProvider.clearAllEphemeralData(applicationContext)
        }
        super.onDestroy()
    }

    private fun configureSystemBarsAppearance() {
        val isDark =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }

    private fun applyWindowInsets() {
        val topBaseTop = binding.topBarContainer.paddingTop
        val topBaseLeft = binding.topBarContainer.paddingLeft
        val topBaseRight = binding.topBarContainer.paddingRight
        val bottomBaseBottom = binding.bottomBarContainer.paddingBottom
        val bottomBaseLeft = binding.bottomBarContainer.paddingLeft
        val bottomBaseRight = binding.bottomBarContainer.paddingRight

        ViewCompat.setOnApplyWindowInsetsListener(binding.mainRoot) { _, windowInsets ->
            val sysBars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())

            binding.topBarContainer.updatePadding(
                left = topBaseLeft + sysBars.left,
                top = topBaseTop + sysBars.top,
                right = topBaseRight + sysBars.right
            )
            binding.contentContainer.updatePadding(
                left = sysBars.left,
                right = sysBars.right
            )
            binding.bottomBarContainer.updatePadding(
                left = bottomBaseLeft + sysBars.left,
                right = bottomBaseRight + sysBars.right,
                bottom = bottomBaseBottom + maxOf(sysBars.bottom, ime.bottom)
            )
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun setupRecyclerView() {
        blockedDomainsAdapter = BlockedDomainsAdapter()
        binding.viewAdblockPanel.rvBlockedDomains.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = blockedDomainsAdapter
            isNestedScrollingEnabled = false
        }
    }

    private fun setupListeners() {
        binding.btnShieldPill.setOnClickListener {
            exitAddressEditMode()
            controller.toggleAdBlockPanel()
        }

        binding.addressDisplayGroup.setOnClickListener {
            enterAddressEditMode()
        }

        binding.btnClearAddress.setOnClickListener {
            binding.etAddressInput.setText("")
            binding.etAddressInput.requestFocus()
        }

        binding.etAddressInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && isEditingAddress) {
                exitAddressEditMode()
            }
        }

        bindSubmitAction(binding.etAddressInput) { raw ->
            exitAddressEditMode()
            submitNavigation(raw)
        }

        bindSubmitAction(binding.viewHome.etHomeSearch) { raw ->
            binding.viewHome.etHomeSearch.setText("")
            hideKeyboard(binding.viewHome.etHomeSearch)
            binding.viewHome.etHomeSearch.clearFocus()
            submitNavigation(raw)
        }

        binding.viewHome.btnHomeSearchGo.setOnClickListener {
            val raw = binding.viewHome.etHomeSearch.text?.toString().orEmpty()
            binding.viewHome.etHomeSearch.setText("")
            hideKeyboard(binding.viewHome.etHomeSearch)
            binding.viewHome.etHomeSearch.clearFocus()
            submitNavigation(raw)
        }

        binding.btnReloadStop.setOnClickListener {
            exitAddressEditMode()
            val current = controller.state.value
            if (current.screenMode != ScreenMode.BROWSING || current.isAdBlockPanelOpen) {
                return@setOnClickListener
            }
            if (current.isLoading) {
                currentSession?.stop()
            } else {
                currentSession?.reload()
            }
        }

        binding.btnNavBack.setOnClickListener {
            exitAddressEditMode()
            handleBackNavigation()
        }

        binding.btnNavForward.setOnClickListener {
            exitAddressEditMode()
            val current = controller.state.value
            if (current.screenMode == ScreenMode.BROWSING &&
                !current.isAdBlockPanelOpen &&
                current.canGoForward
            ) {
                currentSession?.goForward()
            }
        }

        binding.cardToggleAdBlock.setOnClickListener {
            exitAddressEditMode()
            toggleAdBlockAndReload()
        }

        binding.cardResetSession.setOnClickListener {
            performSessionReset()
        }

        binding.viewAdblockPanel.btnCloseAdBlockPanel.setOnClickListener {
            controller.closeAdBlockPanelIfOpen()
        }

        binding.viewAdblockPanel.switchAdBlock.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingPanelSwitch) return@setOnCheckedChangeListener
            if (isChecked != controller.state.value.isAdBlockEnabled) {
                toggleAdBlockAndReload()
            }
        }

        binding.viewAdblockPanel.btnUpdateFilters.setOnClickListener {
            launchOnlineFilterUpdate()
        }
    }

    private fun bindSubmitAction(editText: EditText, onSubmit: (String) -> Unit) {
        editText.setOnEditorActionListener { v, actionId, event ->
            val isAction = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isAction) {
                onSubmit(v.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
        editText.setOnKeyListener { v, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN) {
                onSubmit((v as EditText).text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isEditingAddress) {
                        exitAddressEditMode()
                        return
                    }
                    handleBackNavigation()
                }
            }
        )
    }

    private fun handleBackNavigation() {
        val outcome = controller.onBackPressedOnWeb(controller.state.value.canGoBack)
        when (outcome) {
            BackOutcome.CLOSE_PANEL -> Unit
            BackOutcome.WEB_GO_BACK -> currentSession?.goBack()
            BackOutcome.RETURN_HOME -> {
                clearTransientInputs()
                bridge.resetStats()
                replaceWithFreshPrivateSession()
            }
            BackOutcome.EXIT_APP -> {
                cleanupDispatchedOnFinish = true
                stopService(Intent(this, SessionCleanupService::class.java))
                GeckoRuntimeProvider.clearAllEphemeralData(applicationContext)
                finish()
            }
        }
    }

    private fun submitNavigation(rawInput: String) {
        val resolvedUrl = controller.onSubmitInput(rawInput) ?: return
        val session = currentSession ?: createAndAttachPrivateSession()
        bridge.resetStats()
        session.loadUri(resolvedUrl)
    }

    private fun toggleAdBlockAndReload() {
        val enabled = controller.toggleAdBlock()
        bridge.setEnabled(enabled)
        if (controller.state.value.screenMode == ScreenMode.BROWSING) {
            currentSession?.reload()
        }
    }

    private fun performSessionReset() {
        clearTransientInputs()
        replaceWithFreshPrivateSession()
        GeckoRuntimeProvider.clearAllEphemeralData(applicationContext)
        bridge.resetStats()
        controller.onResetSession()
    }

    private fun launchOnlineFilterUpdate() {
        if (controller.state.value.isUpdatingFilters) return
        controller.onStartFilterUpdate()
        lifecycleScope.launch {
            val updater = FilterUpdater(
                store = filterStore,
                httpClient = UrlConnectionFilterHttpClient()
            )
            val result = updater.updateFromOfficialSources()
            controller.onFinishFilterUpdate(result)
            if (result is UpdateResult.Success) {
                bridge.syncStoredFilters()
                if (controller.state.value.screenMode == ScreenMode.BROWSING) {
                    currentSession?.reload()
                }
            }
        }
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { state ->
                    renderState(state)
                }
            }
        }
    }

    private fun renderState(state: BrowserUiState) {
        val showPanel = state.isAdBlockPanelOpen
        val showBrowsing = state.screenMode == ScreenMode.BROWSING && !showPanel
        val showHome = state.screenMode == ScreenMode.HOME && !showPanel

        binding.geckoView.isVisible = showBrowsing
        binding.viewHome.root.isVisible = showHome
        binding.viewAdblockPanel.root.isVisible = showPanel

        // Top Bar: Shield Pill
        if (state.isAdBlockEnabled) {
            val bg = ContextCompat.getColor(this, R.color.pg_shield_active_bg)
            val fg = ContextCompat.getColor(this, R.color.pg_shield_active_fg)
            binding.btnShieldPill.setCardBackgroundColor(bg)
            binding.ivShieldPillIcon.imageTintList = ColorStateList.valueOf(fg)
            binding.tvShieldPillCount.setTextColor(fg)
            binding.tvShieldPillCount.text = numberFormatter.format(state.blockedCount)
        } else {
            val bg = ContextCompat.getColor(this, R.color.pg_shield_off_bg)
            val fg = ContextCompat.getColor(this, R.color.pg_shield_off_fg)
            binding.btnShieldPill.setCardBackgroundColor(bg)
            binding.ivShieldPillIcon.imageTintList = ColorStateList.valueOf(fg)
            binding.tvShieldPillCount.setTextColor(fg)
            binding.tvShieldPillCount.text = getString(R.string.adblock_off_short)
        }

        // Top Bar: Address Display
        if (state.screenMode == ScreenMode.HOME) {
            val mutedColor = ContextCompat.getColor(this, R.color.pg_on_surface_variant)
            binding.ivAddressSecurity.setImageResource(R.drawable.ic_search)
            binding.ivAddressSecurity.imageTintList = ColorStateList.valueOf(mutedColor)
            binding.ivAddressSecurity.contentDescription = getString(R.string.cd_search_icon)
            binding.tvAddressDisplay.text = getString(R.string.address_hint)
            binding.tvAddressDisplay.setTextColor(mutedColor)
        } else {
            val primaryTextColor = ContextCompat.getColor(this, R.color.pg_on_surface)
            if (state.isSecure) {
                binding.ivAddressSecurity.setImageResource(R.drawable.ic_lock)
                binding.ivAddressSecurity.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.pg_secure_lock)
                )
                binding.ivAddressSecurity.contentDescription = getString(R.string.cd_security_secure)
            } else {
                binding.ivAddressSecurity.setImageResource(R.drawable.ic_lock_open)
                binding.ivAddressSecurity.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.pg_insecure_tint)
                )
                binding.ivAddressSecurity.contentDescription =
                    getString(R.string.cd_security_insecure)
            }
            binding.tvAddressDisplay.text = state.displayHost.ifBlank { state.currentUrl }
            binding.tvAddressDisplay.setTextColor(primaryTextColor)
        }

        // Top Bar: Reload / Stop & Progress Bar
        val reloadActive = state.screenMode == ScreenMode.BROWSING && !showPanel
        binding.btnReloadStop.isEnabled = reloadActive
        binding.btnReloadStop.alpha = if (reloadActive) 1.0f else 0.38f
        if (state.isLoading && state.screenMode == ScreenMode.BROWSING) {
            binding.btnReloadStop.setImageResource(R.drawable.ic_close)
            binding.btnReloadStop.contentDescription = getString(R.string.cd_stop)
        } else {
            binding.btnReloadStop.setImageResource(R.drawable.ic_refresh)
            binding.btnReloadStop.contentDescription = getString(R.string.cd_reload)
        }

        val showProgress = state.screenMode == ScreenMode.BROWSING && !showPanel && state.isLoading
        binding.progressPageLoad.visibility = if (showProgress) View.VISIBLE else View.INVISIBLE
        binding.progressPageLoad.progress = state.progress

        // Home View Status Chip
        if (state.isAdBlockEnabled) {
            binding.viewHome.cardChipAdBlock.setCardBackgroundColor(
                ContextCompat.getColor(this, R.color.pg_shield_active_bg)
            )
            binding.viewHome.tvChipAdBlock.setTextColor(
                ContextCompat.getColor(this, R.color.pg_shield_active_fg)
            )
            binding.viewHome.tvChipAdBlock.text = getString(R.string.chip_adblock_on)
        } else {
            binding.viewHome.cardChipAdBlock.setCardBackgroundColor(
                ContextCompat.getColor(this, R.color.pg_shield_off_bg)
            )
            binding.viewHome.tvChipAdBlock.setTextColor(
                ContextCompat.getColor(this, R.color.pg_shield_off_fg)
            )
            binding.viewHome.tvChipAdBlock.text = getString(R.string.chip_adblock_off)
        }

        // AdBlock Panel
        isBindingPanelSwitch = true
        binding.viewAdblockPanel.switchAdBlock.isChecked = state.isAdBlockEnabled
        isBindingPanelSwitch = false

        binding.viewAdblockPanel.tvPanelBlockedCount.text =
            numberFormatter.format(state.blockedCount)

        if (lastSubmittedDomains != state.topBlockedDomains) {
            lastSubmittedDomains = state.topBlockedDomains
            blockedDomainsAdapter.submitList(state.topBlockedDomains)
        }
        val hasDomains = state.topBlockedDomains.isNotEmpty()
        binding.viewAdblockPanel.rvBlockedDomains.isVisible = hasDomains
        binding.viewAdblockPanel.tvNoBlockedDomains.isVisible = !hasDomains

        val meta = state.filterMetadata
        binding.viewAdblockPanel.tvFilterStatus.text = getString(
            R.string.panel_filter_status_format,
            numberFormatter.format(meta.domainCount),
            meta.sourceLabel
        )
        binding.viewAdblockPanel.tvFilterDetails.text = getString(
            R.string.panel_filter_details_format,
            numberFormatter.format(meta.allowCount),
            formatFilterDate(meta.updatedAtIso)
        )

        binding.viewAdblockPanel.progressFilterUpdate.isVisible = state.isUpdatingFilters
        binding.viewAdblockPanel.btnUpdateFilters.isEnabled = !state.isUpdatingFilters
        binding.viewAdblockPanel.btnUpdateFilters.text = if (state.isUpdatingFilters) {
            getString(R.string.panel_updating)
        } else {
            getString(R.string.panel_update_button)
        }

        val updateMsg = state.filterUpdateMessage
        binding.viewAdblockPanel.tvFilterUpdateMessage.isVisible = !updateMsg.isNullOrBlank()
        if (!updateMsg.isNullOrBlank()) {
            binding.viewAdblockPanel.tvFilterUpdateMessage.text = updateMsg
        }

        // Bottom Bar
        val backEnabled = showPanel || state.screenMode == ScreenMode.BROWSING
        binding.btnNavBack.isEnabled = backEnabled
        binding.btnNavBack.alpha = if (backEnabled) 1.0f else 0.38f

        val forwardEnabled = !showPanel && state.screenMode == ScreenMode.BROWSING && state.canGoForward
        binding.btnNavForward.isEnabled = forwardEnabled
        binding.btnNavForward.alpha = if (forwardEnabled) 1.0f else 0.38f

        if (state.isAdBlockEnabled) {
            val bg = ContextCompat.getColor(this, R.color.pg_shield_active_bg)
            val fg = ContextCompat.getColor(this, R.color.pg_shield_active_fg)
            binding.cardToggleAdBlock.setCardBackgroundColor(bg)
            binding.ivToggleAdBlockIcon.imageTintList = ColorStateList.valueOf(fg)
            binding.tvToggleAdBlockLabel.setTextColor(fg)
            binding.tvToggleAdBlockLabel.text = getString(R.string.btn_adblock_on_label)
            binding.cardToggleAdBlock.contentDescription = getString(R.string.cd_toggle_adblock_on)
        } else {
            val bg = ContextCompat.getColor(this, R.color.pg_shield_off_bg)
            val fg = ContextCompat.getColor(this, R.color.pg_shield_off_fg)
            binding.cardToggleAdBlock.setCardBackgroundColor(bg)
            binding.ivToggleAdBlockIcon.imageTintList = ColorStateList.valueOf(fg)
            binding.tvToggleAdBlockLabel.setTextColor(fg)
            binding.tvToggleAdBlockLabel.text = getString(R.string.btn_adblock_off_label)
            binding.cardToggleAdBlock.contentDescription = getString(R.string.cd_toggle_adblock_off)
        }

        // One-shot Toast
        controller.consumeToast()?.let { message ->
            showToast(message)
        }
    }

    private fun createAndAttachPrivateSession(): GeckoSession {
        sessionCanGoBack = false
        sessionCanGoForward = false
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(true)
            .useTrackingProtection(true)
            .build()
        val session = GeckoSession(settings).apply {
            progressDelegate = this@MainActivity.progressDelegate
            navigationDelegate = this@MainActivity.navigationDelegate
            permissionDelegate = this@MainActivity.permissionDelegate
            contentDelegate = this@MainActivity.contentDelegate
        }
        val runtime = GeckoRuntimeProvider.getOrCreate(applicationContext)
        session.open(runtime)
        binding.geckoView.setSession(session)
        currentSession = session
        return session
    }

    private fun releaseAndCloseCurrentSession() {
        binding.geckoView.releaseSession()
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

    private fun replaceWithFreshPrivateSession() {
        releaseAndCloseCurrentSession()
        createAndAttachPrivateSession()
    }

    private fun handleSessionInterruption(crashedSession: GeckoSession) {
        mainHandler.post {
            if (isFinishing || isDestroyed || currentSession !== crashedSession) return@post
            replaceWithFreshPrivateSession()
            bridge.resetStats()
            controller.onResetSession()
            controller.consumeToast()
            showToast(getString(R.string.toast_session_crash_recovered))
        }
    }

    private fun enterAddressEditMode() {
        if (controller.state.value.isAdBlockPanelOpen) {
            controller.closeAdBlockPanelIfOpen()
        }
        isEditingAddress = true
        binding.addressDisplayGroup.visibility = View.GONE
        binding.addressEditGroup.visibility = View.VISIBLE
        val prefill = if (controller.state.value.screenMode == ScreenMode.BROWSING) {
            controller.state.value.currentUrl
        } else {
            ""
        }
        binding.etAddressInput.setText(prefill)
        binding.etAddressInput.requestFocus()
        if (prefill.isNotEmpty()) {
            binding.etAddressInput.selectAll()
        }
        showKeyboard(binding.etAddressInput)
    }

    private fun exitAddressEditMode() {
        if (!isEditingAddress) return
        isEditingAddress = false
        hideKeyboard(binding.etAddressInput)
        binding.etAddressInput.clearFocus()
        binding.addressEditGroup.visibility = View.GONE
        binding.addressDisplayGroup.visibility = View.VISIBLE
    }

    private fun clearTransientInputs() {
        exitAddressEditMode()
        binding.etAddressInput.setText("")
        binding.viewHome.etHomeSearch.setText("")
        hideKeyboard(binding.viewHome.etHomeSearch)
        binding.viewHome.etHomeSearch.clearFocus()
    }

    private fun showKeyboard(view: View) {
        view.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun showExternalLinkConfirmation(uri: String) {
        if (isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_external_link_title)
            .setMessage(getString(R.string.dialog_external_link_message, uri))
            .setNegativeButton(R.string.dialog_cancel_action, null)
            .setPositiveButton(R.string.dialog_open_action) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()))
                } catch (_: ActivityNotFoundException) {
                    showToast(getString(R.string.toast_no_external_app))
                } catch (_: SecurityException) {
                    showToast(getString(R.string.toast_no_external_app))
                }
            }
            .show()
    }

    private fun showDownloadHandoffDialog(request: DownloadRequest) {
        if (isFinishing || isDestroyed) return
        val url = request.url
        if (url.isBlank()) return
        val lowerUrl = url.lowercase(Locale.ROOT)
        if (!lowerUrl.startsWith("http://") && !lowerUrl.startsWith("https://")) {
            showToast(getString(R.string.toast_no_downloader_app))
            return
        }

        val mimeDisplay = request.mimeType ?: getString(R.string.dialog_download_unknown_mime)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_download_title)
            .setMessage(
                getString(
                    R.string.dialog_download_message,
                    request.filename,
                    mimeDisplay,
                    url
                )
            )
            .setNegativeButton(R.string.dialog_cancel_action, null)
            .setPositiveButton(R.string.dialog_download_action) { _, _ ->
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(url.toUri(), request.mimeType ?: "*/*")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(
                    viewIntent,
                    getString(R.string.chooser_download_title)
                )
                try {
                    startActivity(chooser)
                } catch (_: ActivityNotFoundException) {
                    showToast(getString(R.string.toast_no_downloader_app))
                } catch (_: SecurityException) {
                    showToast(getString(R.string.toast_no_downloader_app))
                }
            }
            .show()
    }

    private fun readBundledFilterMetadata(): FilterMetadata {
        val fallback = FilterMetadata(
            domainCount = 0,
            allowCount = 0,
            updatedAtIso = "",
            sourceLabel = getString(R.string.filter_source_bundled_fallback)
        )
        return try {
            val raw = assets.open(BUNDLED_META_ASSET).bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }
            FilterMetadata.fromJson(raw) ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    private fun formatFilterDate(isoTimestamp: String): String {
        if (isoTimestamp.isBlank()) return getString(R.string.filter_date_unknown)
        return try {
            dateFormatter.format(Instant.parse(isoTimestamp))
        } catch (_: Exception) {
            isoTimestamp
        }
    }

    private fun showToast(message: String) {
        activeToast?.cancel()
        activeToast = Toast.makeText(this, message, Toast.LENGTH_SHORT).also { it.show() }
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
        private const val BUNDLED_META_ASSET = "adblock_ext/filter_meta.json"
    }
}
