package id.privagecko.browser.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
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
import id.privagecko.browser.adblock.DomainCount
import id.privagecko.browser.adblock.FilterMetadata
import id.privagecko.browser.crash.CrashReporter
import id.privagecko.browser.databinding.ActivityMainBinding
import id.privagecko.browser.navigation.DownloadRequest
import id.privagecko.browser.session.BackOutcome
import id.privagecko.browser.session.BrowserController
import id.privagecko.browser.session.BrowserUiState
import id.privagecko.browser.session.GeckoRuntimeProvider
import id.privagecko.browser.session.ScreenMode
import id.privagecko.browser.session.SessionCleanupService
import java.net.URISyntaxException
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var blockedDomainsAdapter: BlockedDomainsAdapter

    private val promptDelegate by lazy { BrowserPromptDelegate(this) }

    private val viewModel: BrowserViewModel by viewModels {
        val app = application as PrivaGeckoApp
        val initialMetadata = app.getFilterStore().readMetadata(readBundledFilterMetadata())
        BrowserViewModel.factory(app, initialMetadata)
    }

    private val controller: BrowserController
        get() = viewModel.controller

    private val indonesianLocale = Locale.forLanguageTag("id-ID")
    private val numberFormatter by lazy { NumberFormat.getIntegerInstance(indonesianLocale) }
    private val dateFormatter by lazy {
        DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm", indonesianLocale)
            .withZone(ZoneId.systemDefault())
    }

    private var isEditingAddress = false
    private var isBindingPanelSwitch = false
    private var cleanupDispatchedOnFinish = false
    private var lastSubmittedDomains: List<DomainCount>? = null
    private var activeToast: Toast? = null
    private var activeDialog: AlertDialog? = null
    private var crashLogDialog: AlertDialog? = null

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

        viewModel.sessionDetachHandler = { session ->
            if (binding.geckoView.session === session) {
                promptDelegate.dismissActivePrompt()
                session.promptDelegate = null
                binding.geckoView.releaseSession()
            }
        }
        val pendingToast = viewModel.executePendingRecoveryIfAny { attachSessionToView(it) }
        if (binding.geckoView.session == null) {
            attachSessionToView(viewModel.getOrCreatePrivateSession())
        }

        setupRecyclerView()
        setupListeners()
        setupBackNavigation()
        observeViewModel()
        showPendingCrashLogIfAny()
        pendingToast?.let { showRecoveryToast(it) }
    }

    override fun onStart() {
        super.onStart()
        runCatching {
            startService(Intent(this, SessionCleanupService::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onHostForegrounded()
    }

    override fun onPause() {
        viewModel.onHostBackgrounding()
        super.onPause()
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        crashLogDialog?.dismiss()
        crashLogDialog = null
        promptDelegate.dismissActivePrompt()
        viewModel.sessionDetachHandler = null
        binding.geckoView.session?.promptDelegate = null
        binding.geckoView.releaseSession()
        if (isFinishing && !isChangingConfigurations) {
            viewModel.closeAllSessions()
            if (!cleanupDispatchedOnFinish) {
                cleanupDispatchedOnFinish = true
                stopService(Intent(this, SessionCleanupService::class.java))
                GeckoRuntimeProvider.clearAllEphemeralData(applicationContext)
            }
        }
        super.onDestroy()
    }

    private fun configureSystemBarsAppearance() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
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
            viewModel.submitNavigation(raw)
        }

        bindSubmitAction(binding.viewHome.etHomeSearch) { raw ->
            binding.viewHome.etHomeSearch.setText("")
            hideKeyboard(binding.viewHome.etHomeSearch)
            binding.viewHome.etHomeSearch.clearFocus()
            viewModel.submitNavigation(raw)
        }

        binding.viewHome.btnHomeSearchGo.setOnClickListener {
            val raw = binding.viewHome.etHomeSearch.text?.toString().orEmpty()
            binding.viewHome.etHomeSearch.setText("")
            hideKeyboard(binding.viewHome.etHomeSearch)
            binding.viewHome.etHomeSearch.clearFocus()
            viewModel.submitNavigation(raw)
        }

        binding.viewHome.tvHomeStatus.setOnClickListener {
            clearFocusedInputAndHideKeyboard()
            controller.toggleAdBlockPanel()
        }

        binding.btnReloadStop.setOnClickListener {
            exitAddressEditMode()
            val current = controller.state.value
            if (current.screenMode != ScreenMode.BROWSING || current.isAdBlockPanelOpen) {
                return@setOnClickListener
            }
            if (current.isLoading) {
                viewModel.currentSession?.stop()
            } else {
                viewModel.currentSession?.reload()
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
                viewModel.currentSession?.goForward()
            }
        }

        binding.btnAdBlock.setOnClickListener {
            clearFocusedInputAndHideKeyboard()
            controller.toggleAdBlockPanel()
        }

        binding.btnAdBlock.setOnLongClickListener {
            clearFocusedInputAndHideKeyboard()
            viewModel.toggleAdBlockAndReload()
            true
        }

        binding.btnResetSession.setOnClickListener {
            performSessionReset()
        }

        binding.viewAdblockPanel.btnCloseAdBlockPanel.setOnClickListener {
            controller.closeAdBlockPanelIfOpen()
        }

        binding.viewAdblockPanel.switchAdBlock.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingPanelSwitch) return@setOnCheckedChangeListener
            if (isChecked != controller.state.value.isAdBlockEnabled) {
                viewModel.toggleAdBlockAndReload()
            }
        }

        binding.viewAdblockPanel.btnUpdateFilters.setOnClickListener {
            viewModel.launchOnlineFilterUpdate()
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
            BackOutcome.WEB_GO_BACK -> viewModel.currentSession?.goBack()
            BackOutcome.RETURN_HOME -> {
                clearTransientInputs()
                promptDelegate.dismissActivePrompt()
                binding.geckoView.session?.promptDelegate = null
                binding.geckoView.releaseSession()
                val freshSession = viewModel.returnToHome()
                attachSessionToView(freshSession)
            }
            BackOutcome.EXIT_APP -> {
                cleanupDispatchedOnFinish = true
                promptDelegate.dismissActivePrompt()
                binding.geckoView.session?.promptDelegate = null
                binding.geckoView.releaseSession()
                viewModel.closeAllSessions()
                stopService(Intent(this, SessionCleanupService::class.java))
                GeckoRuntimeProvider.clearAllEphemeralData(applicationContext)
                finish()
            }
        }
    }

    private fun performSessionReset() {
        clearTransientInputs()
        promptDelegate.dismissActivePrompt()
        binding.geckoView.session?.promptDelegate = null
        binding.geckoView.releaseSession()
        val freshSession = viewModel.resetSession()
        attachSessionToView(freshSession)
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    controller.state.collect { state ->
                        renderState(state)
                    }
                }
                launch {
                    viewModel.uiEvents.collect { event ->
                        handleUiEvent(event)
                    }
                }
            }
        }
    }

    private fun attachSessionToView(session: GeckoSession) {
        session.promptDelegate = promptDelegate
        if (binding.geckoView.session !== session) {
            binding.geckoView.session?.promptDelegate = null
            binding.geckoView.releaseSession()
            binding.geckoView.setSession(session)
        }
    }

    private fun handleUiEvent(event: BrowserUiEvent) {
        when (event) {
            is BrowserUiEvent.ShowExternalLinkDialog -> {
                showExternalLinkConfirmation(event.uri)
            }
            is BrowserUiEvent.ShowExternalIntentDialog -> {
                showExternalIntentConfirmation(
                    intentUri = event.intentUri,
                    targetPackage = event.targetPackage,
                    webFallbackUrl = event.webFallbackUrl
                )
            }
            is BrowserUiEvent.ShowDownloadHandoffDialog -> {
                showDownloadHandoffDialog(event.request)
            }
            is BrowserUiEvent.AttachSession -> {
                if (viewModel.isCurrentActiveSession(event.session)) {
                    attachSessionToView(event.session)
                }
            }
            is BrowserUiEvent.RecoverInterruptedSession -> {
                viewModel.executePendingRecoveryIfAny { attachSessionToView(it) }?.let { kind ->
                    showRecoveryToast(kind)
                }
            }
        }
    }

    private fun showRecoveryToast(kind: RecoveryToastKind) {
        val resId = when (kind) {
            RecoveryToastKind.KILLED_RESTORED -> R.string.toast_tab_killed_restored
            RecoveryToastKind.KILLED_HOME -> R.string.toast_tab_killed_home
            RecoveryToastKind.CRASHED_RELOADED -> R.string.toast_tab_crashed_reloaded
            RecoveryToastKind.CRASHED_HOME -> R.string.toast_tab_crashed_home
        }
        showToast(getString(resId))
    }

    private fun renderState(state: BrowserUiState) {
        val showPanel = state.isAdBlockPanelOpen
        val showBrowsing = state.screenMode == ScreenMode.BROWSING && !showPanel
        val showHome = state.screenMode == ScreenMode.HOME && !showPanel

        binding.geckoView.isVisible = showBrowsing
        binding.viewHome.root.isVisible = showHome
        binding.viewAdblockPanel.root.isVisible = showPanel

        // Top Bar: Address Display
        if (state.screenMode == ScreenMode.HOME) {
            val mutedColor = ContextCompat.getColor(this, R.color.pg_text_secondary)
            binding.ivAddressSecurity.setImageResource(R.drawable.ic_search)
            binding.ivAddressSecurity.imageTintList = ColorStateList.valueOf(mutedColor)
            binding.ivAddressSecurity.contentDescription = getString(R.string.cd_search_icon)
            binding.tvAddressDisplay.text = getString(R.string.address_hint)
            binding.tvAddressDisplay.setTextColor(mutedColor)
        } else {
            val primaryTextColor = ContextCompat.getColor(this, R.color.pg_text_primary)
            if (state.isSecure) {
                binding.ivAddressSecurity.setImageResource(R.drawable.ic_lock)
                binding.ivAddressSecurity.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.pg_text_secondary)
                )
                binding.ivAddressSecurity.contentDescription = getString(R.string.cd_security_secure)
            } else {
                binding.ivAddressSecurity.setImageResource(R.drawable.ic_lock_open)
                binding.ivAddressSecurity.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.pg_accent)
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

        // Home View Status Line
        val ruleCount = state.filterMetadata.domainCount
        if (state.isAdBlockEnabled) {
            binding.viewHome.tvHomeStatus.setTextColor(
                ContextCompat.getColor(this, R.color.pg_text_secondary)
            )
            binding.viewHome.tvHomeStatus.text = if (ruleCount > 0) {
                getString(R.string.home_status_adblock_on_rules, numberFormatter.format(ruleCount))
            } else {
                getString(R.string.home_status_adblock_on)
            }
        } else {
            binding.viewHome.tvHomeStatus.setTextColor(
                ContextCompat.getColor(this, R.color.pg_text_muted)
            )
            binding.viewHome.tvHomeStatus.text = getString(R.string.home_status_adblock_off)
        }

        // AdBlock Panel
        isBindingPanelSwitch = true
        binding.viewAdblockPanel.switchAdBlock.isChecked = state.isAdBlockEnabled
        isBindingPanelSwitch = false

        binding.viewAdblockPanel.tvPanelBlockedCount.text =
            numberFormatter.format(state.blockedCount)
        binding.viewAdblockPanel.tvPanelBlockedCount.setTextColor(
            ContextCompat.getColor(
                this,
                if (state.isAdBlockEnabled) R.color.pg_accent else R.color.pg_text_muted
            )
        )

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
            val formattedCount = numberFormatter.format(state.blockedCount)
            val iconColor = ContextCompat.getColor(this, R.color.pg_accent)
            val countColor = ContextCompat.getColor(
                this,
                if (state.blockedCount > 0) R.color.pg_accent else R.color.pg_text_secondary
            )
            binding.ivAdBlockIcon.imageTintList = ColorStateList.valueOf(iconColor)
            binding.tvAdBlockCount.setTextColor(countColor)
            binding.tvAdBlockCount.text = formattedCount
            binding.btnAdBlock.contentDescription =
                getString(R.string.cd_adblock_panel_on, formattedCount)
        } else {
            val muted = ContextCompat.getColor(this, R.color.pg_text_muted)
            binding.ivAdBlockIcon.imageTintList = ColorStateList.valueOf(muted)
            binding.tvAdBlockCount.setTextColor(muted)
            binding.tvAdBlockCount.text = getString(R.string.adblock_off_short)
            binding.btnAdBlock.contentDescription = getString(R.string.cd_adblock_panel_off)
        }

        // One-shot Toast
        controller.consumeToast()?.let { message ->
            showToast(message)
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

    private fun clearFocusedInputAndHideKeyboard() {
        exitAddressEditMode()
        if (binding.etAddressInput.hasFocus()) {
            hideKeyboard(binding.etAddressInput)
            binding.etAddressInput.clearFocus()
        }
        if (binding.viewHome.etHomeSearch.hasFocus()) {
            hideKeyboard(binding.viewHome.etHomeSearch)
            binding.viewHome.etHomeSearch.clearFocus()
        }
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
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_external_link_title)
            .setMessage(getString(R.string.dialog_external_link_message, uri))
            .setNegativeButton(R.string.dialog_cancel_action, null)
            .setPositiveButton(R.string.dialog_open_action) { _, _ ->
                try {
                    viewModel.onHostBackgrounding()
                    startActivity(Intent(Intent.ACTION_VIEW, uri.toUri().normalizeScheme()))
                } catch (_: ActivityNotFoundException) {
                    showToast(getString(R.string.toast_no_external_app))
                } catch (_: SecurityException) {
                    showToast(getString(R.string.toast_no_external_app))
                }
            }
            .setOnDismissListener { activeDialog = null }
            .show()
    }

    private fun showExternalIntentConfirmation(
        intentUri: String,
        targetPackage: String?,
        webFallbackUrl: String?
    ) {
        if (isFinishing || isDestroyed) return
        activeDialog?.dismiss()
        val message = if (!targetPackage.isNullOrBlank()) {
            getString(R.string.dialog_external_intent_message_with_pkg, targetPackage)
        } else {
            getString(R.string.dialog_external_intent_message_generic)
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_external_intent_title)
            .setMessage(message)
            .setNegativeButton(R.string.dialog_cancel_action, null)
            .setPositiveButton(R.string.dialog_open_in_app_action) { _, _ ->
                launchHardenedExternalIntent(intentUri, webFallbackUrl)
            }
            .setOnDismissListener { activeDialog = null }

        if (!webFallbackUrl.isNullOrBlank()) {
            builder.setNeutralButton(R.string.dialog_open_in_browser_action) { _, _ ->
                viewModel.loadInCurrentSession(webFallbackUrl)
            }
        }
        activeDialog = builder.show()
    }

    private fun launchHardenedExternalIntent(intentUri: String, webFallbackUrl: String?) {
        val fallbackToBrowser = {
            if (!webFallbackUrl.isNullOrBlank()) {
                showToast(getString(R.string.toast_external_app_fallback_browser))
                viewModel.loadInCurrentSession(webFallbackUrl)
            } else {
                showToast(getString(R.string.toast_no_external_app))
            }
        }

        val parsed = try {
            Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME)
        } catch (_: URISyntaxException) {
            fallbackToBrowser()
            return
        }

        val action = parsed.action
        if (action != null && action != Intent.ACTION_VIEW) {
            fallbackToBrowser()
            return
        }
        val scheme = parsed.data?.scheme?.lowercase(Locale.ROOT)
        if (scheme != null && scheme in BLOCKED_EXTERNAL_SCHEMES) {
            fallbackToBrowser()
            return
        }

        parsed.action = Intent.ACTION_VIEW
        parsed.addCategory(Intent.CATEGORY_BROWSABLE)
        parsed.component = null
        parsed.selector = null
        parsed.flags = parsed.flags and (
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            ).inv()

        try {
            viewModel.onHostBackgrounding()
            startActivity(parsed)
        } catch (_: ActivityNotFoundException) {
            fallbackToBrowser()
        } catch (_: SecurityException) {
            fallbackToBrowser()
        }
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
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(this)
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
            .setOnDismissListener { activeDialog = null }
            .show()
    }

    private fun showPendingCrashLogIfAny() {
        // consume() deletes the file, so the report is shown at most once.
        val log = CrashReporter.consumePendingLog(applicationContext) ?: return
        if (isFinishing || isDestroyed) return
        val pad = (16 * resources.displayMetrics.density).toInt()
        val textView = TextView(this).apply {
            text = log
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.pg_text_primary))
            setTextIsSelectable(true)
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val scroll = ScrollView(this).apply { addView(textView) }
        crashLogDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.crash_dialog_title)
            .setView(scroll)
            .setPositiveButton(R.string.crash_dialog_copy) { _, _ ->
                copyCrashLog(log)
            }
            .setNegativeButton(R.string.crash_dialog_close, null)
            .setOnDismissListener { crashLogDialog = null }
            .show()
    }

    private fun copyCrashLog(log: String) {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.crash_clip_label), log))
        }
        // Android 13+ shows its own clipboard confirmation.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            showToast(getString(R.string.toast_crash_log_copied))
        }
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

    companion object {
        private const val BUNDLED_META_ASSET = "adblock_ext/filter_meta.json"
        private val BLOCKED_EXTERNAL_SCHEMES = setOf(
            "file",
            "content",
            "javascript",
            "data",
            "intent",
            "android-app",
            "blob",
            "about",
            "chrome",
            "resource",
            "moz-extension"
        )
    }
}
