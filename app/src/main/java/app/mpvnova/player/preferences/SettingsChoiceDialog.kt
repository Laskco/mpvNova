package app.mpvnova.player.preferences

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.text.InputType
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.MPVActivity
import app.mpvnova.player.R
import app.mpvnova.player.StackedDialogManager
import app.mpvnova.player.initScreensaverTimeInput
import app.mpvnova.player.registerStackedChildDialog
import app.mpvnova.player.screensaverInputToSeconds
import app.mpvnova.player.databinding.DialogScreensaverLogoBinding
import app.mpvnova.player.databinding.DialogScreensaverTimeInputBinding
import app.mpvnova.player.databinding.DialogSettingsChoiceBinding
import app.mpvnova.player.databinding.DialogSettingsConfirmationBinding
import app.mpvnova.player.databinding.DialogSettingsInputBinding
import app.mpvnova.player.databinding.DialogSettingsProgressBinding

private const val DIALOG_WIDTH_FRACTION = 0.5f
private const val DIALOG_MAX_WIDTH_DP = 560f
private const val CHOICE_LIST_MAX_HEIGHT_DP = 300f
private const val DISABLED_CHOICE_ALPHA = 0.58f

// A single-choice dialog styled like the mpv.conf editor (app-themed shell, styled rows),
// so the screensaver settings match the rest of the app instead of the default picker.
internal fun Fragment.showSettingsChoiceDialog(
    title: CharSequence,
    items: List<SettingsChoiceItem>,
    message: CharSequence? = null,
    eyebrow: CharSequence? = null,
    onCancel: (() -> Unit)? = null,
) {
    showSettingsChoiceDialog(
        requireActivity(),
        layoutInflater,
        title,
        items,
        message = message,
        eyebrow = eyebrow,
        onCancel = onCancel,
    )
}

internal fun Context.showSettingsChoiceDialog(
    title: CharSequence,
    items: List<SettingsChoiceItem>,
    message: CharSequence? = null,
    eyebrow: CharSequence? = null,
    onCancel: (() -> Unit)? = null,
) {
    showSettingsChoiceDialog(this, LayoutInflater.from(this), title, items, message, eyebrow, onCancel)
}

@Suppress("LongParameterList")
private fun showSettingsChoiceDialog(
    context: Context,
    inflater: LayoutInflater,
    title: CharSequence,
    items: List<SettingsChoiceItem>,
    message: CharSequence? = null,
    eyebrow: CharSequence? = null,
    onCancel: (() -> Unit)? = null,
) {
    val binding = DialogSettingsChoiceBinding.inflate(inflater)
    binding.choiceEyebrow.text = eyebrow
    binding.choiceEyebrow.isVisible = !eyebrow.isNullOrBlank()
    binding.choiceTitle.text = title
    binding.choiceMessage.text = message
    binding.choiceMessage.isVisible = !message.isNullOrBlank()
    binding.choiceListCard.isVisible = items.isNotEmpty()
    binding.choiceScroll.maxHeightPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, CHOICE_LIST_MAX_HEIGHT_DP, context.resources.displayMetrics
    ).toInt()
    val dialog = AlertDialog.Builder(context).setView(binding.root).create()
    var itemSelected = false
    var selectedRow: View? = null
    for (item in items) {
        val row = inflater.inflate(R.layout.dialog_setting_option_item, binding.choiceRows, false)
        row.findViewById<TextView>(R.id.optionTitleText).text = item.title
        val detailView = row.findViewById<TextView>(R.id.optionDetailText)
        if (item.detail.isNullOrEmpty()) detailView.isVisible = false else detailView.text = item.detail
        row.findViewById<ImageView>(R.id.optionCheck).visibility =
            if (item.checked) View.VISIBLE else View.INVISIBLE
        if (item.checked) selectedRow = row
        row.isEnabled = item.enabled
        row.isFocusable = item.enabled
        row.alpha = if (item.enabled) 1f else DISABLED_CHOICE_ALPHA
        if (item.enabled) {
            row.setOnClickListener {
                itemSelected = true
                dialog.dismiss()
                StackedDialogManager.onDialogDismissed(context, dialog)
                item.onClick()
            }
        }
        binding.choiceRows.addView(row)
    }
    binding.choiceCancelBtn.setOnClickListener { dialog.dismiss() }
    if (onCancel != null) {
        attachChoiceDialogCancelListener(context, dialog, { itemSelected }, onCancel)
    }
    dialog.show()
    dialog.styleAsTvPanel()
    val focusRow = selectedRow?.takeIf { it.isEnabled } ?: (0 until binding.choiceRows.childCount)
        .map(binding.choiceRows::getChildAt)
        .firstOrNull(View::isEnabled)
    focusRow?.post {
        if (!focusRow.requestFocus() && focusRow === selectedRow) {
            focusRow.requestRectangleOnScreen(Rect(0, 0, focusRow.width, focusRow.height), true)
        }
    }
}

private fun attachChoiceDialogCancelListener(
    context: Context,
    dialog: AlertDialog,
    wasItemSelected: () -> Boolean,
    onCancel: () -> Unit,
) {
    dialog.setOnDismissListener {
        if (!wasItemSelected()) {
            val host = StackedDialogManager.findHostActivity(context)
            if (host == null || (!host.isFinishing && !host.isDestroyed)) {
                onCancel()
            }
        }
    }
}

internal fun Fragment.showSettingsMultiChoiceDialog(
    title: CharSequence,
    entries: Array<CharSequence>,
    entryValues: Array<CharSequence>,
    initialValues: Set<String>,
    message: CharSequence? = null,
    onConfirm: (Set<String>) -> Unit,
) {
    val context = requireActivity()
    val inflater = layoutInflater
    val binding = DialogSettingsChoiceBinding.inflate(inflater)
    binding.choiceEyebrow.isVisible = false
    binding.choiceTitle.text = title
    binding.choiceMessage.text = message
    binding.choiceMessage.isVisible = !message.isNullOrBlank()
    binding.choiceListCard.isVisible = entries.isNotEmpty()
    binding.choiceScroll.maxHeightPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, CHOICE_LIST_MAX_HEIGHT_DP, context.resources.displayMetrics
    ).toInt()
    val selected = LinkedHashSet(initialValues)
    val dialog = AlertDialog.Builder(context).setView(binding.root).create()
    var firstRow: View? = null
    for (index in entries.indices) {
        val value = entryValues[index].toString()
        val row = inflater.inflate(R.layout.dialog_setting_option_item, binding.choiceRows, false)
        row.findViewById<TextView>(R.id.optionTitleText).text = entries[index]
        row.findViewById<TextView>(R.id.optionDetailText).isVisible = false
        val checkView = row.findViewById<ImageView>(R.id.optionCheck)
        fun updateCheck() {
            val isChecked = value in selected
            checkView.visibility = if (isChecked) View.VISIBLE else View.INVISIBLE
            row.isSelected = isChecked
        }
        updateCheck()
        row.setOnClickListener {
            if (!selected.remove(value)) {
                selected.add(value)
            }
            updateCheck()
        }
        if (firstRow == null) firstRow = row
        binding.choiceRows.addView(row)
    }
    binding.choiceCancelBtn.setOnClickListener { dialog.dismiss() }
    binding.choiceConfirmBtn.isVisible = true
    binding.choiceConfirmBtn.setOnClickListener {
        dialog.dismiss()
        StackedDialogManager.onDialogDismissed(context, dialog)
        onConfirm(LinkedHashSet(selected))
    }
    dialog.show()
    dialog.styleAsTvPanel()
    firstRow?.post { firstRow.requestFocus() }
}

internal fun Fragment.showSettingsInputDialog(
    title: CharSequence,
    message: CharSequence?,
    initialValue: String,
    inputType: Int = InputType.TYPE_CLASS_TEXT,
    secure: Boolean = false,
    showClearAll: Boolean = false,
    validate: (String) -> CharSequence? = { null },
    onConfirm: (String) -> Unit,
) {
    val binding = DialogSettingsInputBinding.inflate(layoutInflater)
    binding.inputTitle.text = title
    binding.inputTitle.labelFor = binding.inputValue.id
    binding.inputMessage.text = message ?: ""
    binding.inputMessage.isVisible = !message.isNullOrBlank()
    binding.inputValue.inputType = inputType
    if (secure) {
        binding.inputValue.isSaveEnabled = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            binding.inputValue.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    binding.inputValue.setText(initialValue)
    binding.inputValue.selectAll()
    binding.inputValue.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
    binding.inputValue.setOnEditorActionListener { _, actionId, event ->
        val isSubmit = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
            actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
            (event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
                event.action == android.view.KeyEvent.ACTION_DOWN)
        if (isSubmit) {
            binding.inputOkBtn.performClick()
            true
        } else {
            false
        }
    }
    val dialog = AlertDialog.Builder(requireActivity()).setView(binding.root).create()
    binding.inputCancelBtn.setOnClickListener { dialog.dismiss() }
    binding.inputClearBtn.isVisible = showClearAll
    binding.inputActionSpacer.isVisible = showClearAll
    binding.inputClearBtn.setOnClickListener {
        binding.inputValue.text?.clear()
        binding.inputValue.error = null
        binding.inputValue.requestFocus()
    }
    binding.inputOkBtn.setOnClickListener {
        val value = binding.inputValue.text?.toString().orEmpty()
        val error = validate(value)
        if (error == null) {
            dialog.dismiss()
            StackedDialogManager.onDialogDismissed(requireActivity(), dialog)
            onConfirm(value)
        } else {
            binding.inputValue.error = error
            binding.inputValue.requestFocus()
        }
    }
    dialog.show()
    dialog.styleAsTvPanel()
    if (secure) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    binding.inputValue.requestFocus()
}

internal fun Fragment.showSettingsConfirmationDialog(
    title: CharSequence,
    message: CharSequence,
    confirmText: CharSequence,
    onConfirm: () -> Unit,
) {
    showSettingsConfirmationDialog(requireActivity(), layoutInflater, title, message, confirmText, onConfirm)
}

internal fun Activity.showSettingsConfirmationDialog(
    title: CharSequence,
    message: CharSequence,
    confirmText: CharSequence,
    onConfirm: () -> Unit,
) {
    showSettingsConfirmationDialog(this, layoutInflater, title, message, confirmText, onConfirm)
}

internal fun Activity.showSettingsProgressDialog(message: CharSequence): AlertDialog {
    val binding = DialogSettingsProgressBinding.inflate(layoutInflater)
    binding.progressMessage.text = message
    return AlertDialog.Builder(this)
        .setView(binding.root)
        .create()
        .also { dialog ->
            dialog.setCancelable(false)
            dialog.show()
            dialog.styleAsTvPanel()
        }
}

private fun showSettingsConfirmationDialog(
    activity: Activity,
    inflater: LayoutInflater,
    title: CharSequence,
    message: CharSequence,
    confirmText: CharSequence,
    onConfirm: () -> Unit,
) {
    val binding = DialogSettingsConfirmationBinding.inflate(inflater)
    binding.confirmationTitle.text = title
    binding.confirmationMessage.text = message
    binding.confirmationConfirmBtn.text = confirmText
    val dialog = AlertDialog.Builder(activity).setView(binding.root).create()
    binding.confirmationCancelBtn.setOnClickListener { dialog.dismiss() }
    binding.confirmationConfirmBtn.setOnClickListener {
        dialog.dismiss()
        StackedDialogManager.onDialogDismissed(activity, dialog)
        onConfirm()
    }
    dialog.show()
    dialog.styleAsTvPanel()
    binding.confirmationCancelBtn.requestFocus()
}

// The custom-logo actions as a button dialog, mirroring the mpv.conf editor's button row.
internal fun Fragment.showScreensaverLogoDialog(
    hasCustom: Boolean,
    onChoose: () -> Unit,
    onReset: () -> Unit,
) {
    val binding = DialogScreensaverLogoBinding.inflate(layoutInflater)
    binding.logoMessage.setText(
        if (hasCustom) R.string.pref_screensaver_logo_custom else R.string.pref_screensaver_logo_default
    )
    binding.logoResetBtn.isVisible = hasCustom
    val host = requireActivity()
    val dialog = AlertDialog.Builder(host).setView(binding.root).create()
    binding.logoChooseBtn.setOnClickListener {
        dialog.dismiss()
        StackedDialogManager.onDialogDismissed(host, dialog)
        onChoose()
    }
    binding.logoResetBtn.setOnClickListener {
        dialog.dismiss()
        StackedDialogManager.onDialogDismissed(host, dialog)
        onReset()
    }
    binding.logoCancelBtn.setOnClickListener { dialog.dismiss() }
    dialog.show()
    dialog.styleAsTvPanel()
    binding.logoChooseBtn.requestFocus()
}

// A numeric idle-time input styled like the mpv.conf editor, shared by settings + the drawer.
internal fun Fragment.showScreensaverTimeInputDialog(currentSeconds: Int, onOk: (Int) -> Unit) {
    val binding = DialogScreensaverTimeInputBinding.inflate(layoutInflater)
    initScreensaverTimeInput(binding, currentSeconds)
    val host = requireActivity()
    val dialog = AlertDialog.Builder(host).setView(binding.root).create()
    binding.timeCancelBtn.setOnClickListener { dialog.dismiss() }
    binding.timeOkBtn.setOnClickListener {
        val seconds = screensaverInputToSeconds(binding)
        dialog.dismiss()
        StackedDialogManager.onDialogDismissed(host, dialog)
        onOk(seconds)
    }
    dialog.show()
    dialog.styleAsTvPanel()
    binding.minutesInput.requestFocus()
}

// Transparent, width-bounded window so only the shell shows (correct theme colours) and the
// content wraps to its own height, keeping the button row on-screen.
internal fun Dialog.styleAsTvPanel(
    applyDepth: Boolean = true,
    registerAsStackedChild: Boolean = true,
) {
    if (applyDepth) {
        AppearanceTheme.applyDialogShellDepth(context, this)
    }
    AppearanceTheme.applyDialogBackdropDim(context, this)
    val metrics = context.resources.displayMetrics
    val maxWidthPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, DIALOG_MAX_WIDTH_DP, metrics
    ).toInt()
    window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        decorView.setPadding(0, 0, 0, 0)
        setLayout(
            minOf((metrics.widthPixels * DIALOG_WIDTH_FRACTION).toInt(), maxWidthPx),
            WindowManager.LayoutParams.WRAP_CONTENT,
        )
    }
    val hostActivity = StackedDialogManager.findHostActivity(context)
    if (registerAsStackedChild && hostActivity is MPVActivity && hostActivity.overlayChrome.hasOpenDialog) {
        hostActivity.registerStackedChildDialog(this)
    } else if (hostActivity != null) {
        StackedDialogManager.register(hostActivity, this)
    }
}
