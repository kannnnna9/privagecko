package id.privagecko.browser.ui

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import id.privagecko.browser.R
import java.util.concurrent.atomic.AtomicBoolean
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession

/**
 * Minimal UI-thread [GeckoSession.PromptDelegate] for HTML form controls (`<select>`),
 * `window.alert`, and `window.confirm`. Leaves login/address autofill saving unset to preserve
 * PrivaGecko's zero-persistence guarantee.
 */
class BrowserPromptDelegate(
    private val activity: Activity
) : GeckoSession.PromptDelegate {

    private var activeDialog: AlertDialog? = null

    fun dismissActivePrompt() {
        val dialog = activeDialog ?: return
        activeDialog = null
        runCatching { dialog.dismiss() }
    }

    override fun onAlertPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.AlertPrompt
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        if (activity.isFinishing || activity.isDestroyed) {
            return GeckoResult.fromValue(prompt.dismiss())
        }
        dismissActivePrompt()

        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val completed = AtomicBoolean(false)
        fun completeOnce(response: GeckoSession.PromptDelegate.PromptResponse) {
            if (completed.compareAndSet(false, true)) {
                result.complete(response)
            }
        }

        val builder = MaterialAlertDialogBuilder(activity)
            .setPositiveButton(R.string.prompt_ok) { _, _ ->
                completeOnce(prompt.dismiss())
            }
            .setOnCancelListener {
                completeOnce(prompt.dismiss())
            }

        prompt.title?.takeIf { it.isNotBlank() }?.let { builder.setTitle(it) }
        prompt.message?.takeIf { it.isNotBlank() }?.let { builder.setMessage(it) }

        showPromptDialog(prompt, builder) {
            completeOnce(prompt.dismiss())
        }
        return result
    }

    override fun onButtonPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.ButtonPrompt
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        if (activity.isFinishing || activity.isDestroyed) {
            return GeckoResult.fromValue(prompt.dismiss())
        }
        dismissActivePrompt()

        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val completed = AtomicBoolean(false)
        fun completeOnce(response: GeckoSession.PromptDelegate.PromptResponse) {
            if (completed.compareAndSet(false, true)) {
                result.complete(response)
            }
        }

        val builder = MaterialAlertDialogBuilder(activity)
            .setPositiveButton(R.string.prompt_ok) { _, _ ->
                completeOnce(
                    prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE)
                )
            }
            .setNegativeButton(R.string.dialog_cancel_action) { _, _ ->
                completeOnce(
                    prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE)
                )
            }
            .setOnCancelListener {
                completeOnce(prompt.dismiss())
            }

        prompt.title?.takeIf { it.isNotBlank() }?.let { builder.setTitle(it) }
        prompt.message?.takeIf { it.isNotBlank() }?.let { builder.setMessage(it) }

        showPromptDialog(prompt, builder) {
            completeOnce(prompt.dismiss())
        }
        return result
    }

    override fun onChoicePrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.ChoicePrompt
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        if (activity.isFinishing || activity.isDestroyed) {
            return GeckoResult.fromValue(prompt.dismiss())
        }

        val items = flattenChoices(prompt.choices)
        if (items.isEmpty()) {
            return GeckoResult.fromValue(prompt.dismiss())
        }

        dismissActivePrompt()

        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val completed = AtomicBoolean(false)
        fun completeOnce(response: GeckoSession.PromptDelegate.PromptResponse) {
            if (completed.compareAndSet(false, true)) {
                result.complete(response)
            }
        }

        val labels = items.map { it.label }.toTypedArray()
        val builder = MaterialAlertDialogBuilder(activity)
            .setNegativeButton(R.string.dialog_cancel_action) { _, _ ->
                completeOnce(prompt.dismiss())
            }
            .setOnCancelListener {
                completeOnce(prompt.dismiss())
            }

        val titleText = prompt.title?.takeIf { it.isNotBlank() }
            ?: prompt.message?.takeIf { it.isNotBlank() }
        titleText?.let { builder.setTitle(it) }

        if (prompt.type == GeckoSession.PromptDelegate.ChoicePrompt.Type.MULTIPLE) {
            val checked = BooleanArray(items.size) { idx -> items[idx].selected }
            builder.setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            builder.setPositiveButton(R.string.prompt_ok) { _, _ ->
                val selected = items.filterIndexed { idx, _ -> checked[idx] }.toTypedArray()
                completeOnce(prompt.confirm(selected))
            }
        } else {
            val selectedIdx = items.indexOfFirst { it.selected }
            builder.setSingleChoiceItems(labels, selectedIdx) { dialog, which ->
                completeOnce(prompt.confirm(items[which]))
                dialog.dismiss()
            }
        }

        showPromptDialog(prompt, builder) {
            completeOnce(prompt.dismiss())
        }
        return result
    }

    private fun showPromptDialog(
        prompt: GeckoSession.PromptDelegate.BasePrompt,
        builder: MaterialAlertDialogBuilder,
        onDismissFallback: () -> Unit
    ) {
        val dialog = builder.create()
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
            }
            onDismissFallback()
        }
        prompt.setDelegate(object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(p: GeckoSession.PromptDelegate.BasePrompt) {
                if (activeDialog === dialog) {
                    activeDialog = null
                }
                runCatching { dialog.dismiss() }
            }
        })
        dialog.show()
    }

    private fun flattenChoices(
        choices: Array<GeckoSession.PromptDelegate.ChoicePrompt.Choice>?
    ): List<GeckoSession.PromptDelegate.ChoicePrompt.Choice> {
        if (choices.isNullOrEmpty()) return emptyList()
        val flat = mutableListOf<GeckoSession.PromptDelegate.ChoicePrompt.Choice>()
        for (choice in choices) {
            if (choice.separator || choice.disabled) continue
            val nested = choice.items
            if (!nested.isNullOrEmpty()) {
                flat += flattenChoices(nested)
            } else if (choice.label.isNotBlank()) {
                flat += choice
            }
        }
        return flat
    }
}
