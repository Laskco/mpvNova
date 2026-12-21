package app.mpvnova.player.preferences

import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.R
import app.mpvnova.player.StackedDialogManager
import app.mpvnova.player.UiFont
import app.mpvnova.player.databinding.DialogAppUpdateBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

private const val NOTES_SCROLL_HEIGHT_DP = 210f

internal class ActiveUpdateDialog(
    val dialog: AlertDialog,
    val binding: DialogAppUpdateBinding,
    var onDismiss: (() -> Unit)? = null,
)

internal fun AppUpdateManager.showAvailableUpdateDialog(release: ReleaseInfo) {
    showGlassDialog(
        GlassDialogOptions(
            title = activity.getString(R.string.update_available_title),
            version = activity.getString(R.string.update_new_version, release.tagName),
            releaseTitle = release.displayTitle(),
            notesHeading = activity.getString(R.string.update_notes_heading),
            notes = renderReleaseMarkdown(
                activity,
                release.notes.ifBlank { activity.getString(R.string.update_notes_empty) },
            ),
            primaryText = activity.getString(R.string.update_download),
            ignoreText = activity.getString(R.string.update_ignore),
            onPrimary = { downloadUpdate(release) },
            onIgnore = { AppUpdateAvailability.ignoreRelease(activity, release) }
        )
    )
}

internal fun AppUpdateManager.showDownloadedUpdateDialog(release: ReleaseInfo, apkFile: File) {
    showGlassDialog(
        GlassDialogOptions(
            title = activity.getString(R.string.update_available_title),
            version = activity.getString(R.string.update_new_version, release.tagName),
            releaseTitle = activity.getString(R.string.update_download_complete_title),
            notesHeading = release.displayTitle(),
            notes = activity.getString(
                R.string.update_download_complete,
                release.tagName,
                release.assetName
            ),
            primaryText = activity.getString(R.string.update_install),
            compactContent = true,
            onPrimary = { installDownloadedApk(release.tagName, apkFile) }
        )
    ) {
        Handler(Looper.getMainLooper()).post {
            if (pendingInstallApk != apkFile)
                releaseDownloadedApk(apkFile)
        }
    }
}

internal fun AppUpdateManager.showBusy(message: String) {
    val options = GlassDialogOptions(
        title = activity.getString(R.string.update_available_title),
        releaseTitle = message,
        showClose = false,
        showProgress = true,
    )
    val existing = busyDialog
    if (existing != null && existing.dialog.isShowing) {
        existing.onDismiss = null
        existing.dialog.setCancelable(false)
        bindGlassDialog(existing.dialog, existing.binding, options)
        return
    }
    hideBusy()
    val created = createAndShowGlassDialog(options, cancelable = false, onDismiss = null)
    busyDialog = created
}

internal fun AppUpdateManager.hideBusy() {
    busyDialog?.dialog?.dismiss()
    busyDialog = null
}

internal fun AppUpdateManager.showError(message: String) {
    showGlassDialog(
        GlassDialogOptions(
            title = activity.getString(R.string.update_error_title),
            notes = message,
            compactContent = true,
        )
    )
}

internal fun AppUpdateManager.showGlassDialog(
    options: GlassDialogOptions,
    onDismiss: (() -> Unit)? = null,
): AlertDialog {
    val existingBusy = busyDialog
    if (existingBusy != null && existingBusy.dialog.isShowing) {
        busyDialog = null
        existingBusy.onDismiss = onDismiss
        existingBusy.dialog.setCancelable(true)
        existingBusy.dialog.setCanceledOnTouchOutside(true)
        bindGlassDialog(existingBusy.dialog, existingBusy.binding, options)
        existingBusy.binding.dialogFocusTarget()?.requestFocus()
        existingBusy.binding.root.post {
            if (existingBusy.dialog.isShowing) {
                existingBusy.binding.dialogFocusTarget()?.requestFocus()
            }
        }
        return existingBusy.dialog
    }
    hideBusy()
    return createAndShowGlassDialog(options, cancelable = true, onDismiss = onDismiss).dialog
}

private fun AppUpdateManager.createAndShowGlassDialog(
    options: GlassDialogOptions,
    cancelable: Boolean,
    onDismiss: (() -> Unit)?,
): ActiveUpdateDialog {
    val binding = DialogAppUpdateBinding.inflate(activity.layoutInflater)
    UiFont.applyToViewTree(binding.root)
    AppearanceTheme.applyTextPaletteToViewTree(binding.root)
    val dialog = MaterialAlertDialogBuilder(activity)
        .setView(binding.root)
        .create()
    dialog.setCancelable(cancelable)
    val active = ActiveUpdateDialog(dialog, binding, onDismiss)
    bindGlassDialog(dialog, binding, options)
    showHostedDialog(dialog, binding.root) {
        if (busyDialog === active) {
            busyDialog = null
        }
        active.onDismiss?.invoke()
    }
    dialog.styleAsTvPanel(registerAsStackedChild = false)
    binding.dialogFocusTarget()?.requestFocus()
    return active
}

private fun bindGlassDialog(
    dialog: AlertDialog,
    binding: DialogAppUpdateBinding,
    options: GlassDialogOptions,
) {
    binding.updateTitle.text = options.title
    binding.updateProgress.visibility = if (options.showProgress) View.VISIBLE else View.GONE
    binding.updateVersion.setTextOrGone(options.version)
    binding.updateReleaseTitle.setTextOrGone(options.releaseTitle)
    binding.updateNotesHeading.setTextOrGone(options.notesHeading)
    binding.updateNotes.text = options.notes
    binding.updateNotesScroll.visibility = if (options.notes.isBlank()) View.GONE else View.VISIBLE
    binding.updateNotesScroll.scrollTo(0, 0)
    val targetNotesHeight = if (options.compactContent) {
        ViewGroup.LayoutParams.WRAP_CONTENT
    } else {
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            NOTES_SCROLL_HEIGHT_DP,
            binding.root.resources.displayMetrics,
        ).toInt()
    }
    if (binding.updateNotesScroll.layoutParams.height != targetNotesHeight) {
        binding.updateNotesScroll.layoutParams = binding.updateNotesScroll.layoutParams.apply {
            height = targetNotesHeight
        }
    }

    binding.updateCloseButton.visibility = if (options.showClose) View.VISIBLE else View.GONE
    binding.updateCloseButton.setOnClickListener { dialog.dismiss() }

    configurePrimaryButton(binding, options) { dialog.dismiss() }
    configureIgnoreButton(binding, options) { dialog.dismiss() }

    binding.updateActions.visibility =
        if (
            binding.updateCloseButton.visibility == View.VISIBLE ||
            binding.updatePrimaryButton.visibility == View.VISIBLE ||
            binding.updateIgnoreButton.visibility == View.VISIBLE
        ) View.VISIBLE else View.GONE
}

private fun AppUpdateManager.showHostedDialog(
    dialog: AlertDialog,
    root: View,
    onDismiss: (() -> Unit)?,
) {
    dialog.setOnKeyListener { _, _, _ ->
        onDialogKeyEvent?.invoke()
        false
    }
    dialog.setOnDismissListener {
        StackedDialogManager.onDialogDismissed(activity, dialog)
        onHostedDialogDismissed(dialog)
        onDismiss?.invoke()
    }
    root.addOnAttachStateChangeListener(
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit

            override fun onViewDetachedFromWindow(view: View) {
                view.removeOnAttachStateChangeListener(this)
                onHostedDialogDetached()
            }
        }
    )
    onHostedDialogShowing(dialog)
    var shown = false
    try {
        dialog.show()
        shown = true
    } finally {
        if (!shown) {
            onHostedDialogFailedToShow(dialog)
        }
    }
}

private fun configurePrimaryButton(binding: DialogAppUpdateBinding, options: GlassDialogOptions, dismiss: () -> Unit) {
    if (options.primaryText == null || options.onPrimary == null) {
        binding.updatePrimaryButton.visibility = View.GONE
        binding.updatePrimaryButton.setOnClickListener(null)
    } else {
        binding.updatePrimaryButton.visibility = View.VISIBLE
        binding.updatePrimaryButton.text = options.primaryText
        binding.updatePrimaryButton.setOnClickListener {
            dismiss()
            options.onPrimary()
        }
    }
}

private fun configureIgnoreButton(binding: DialogAppUpdateBinding, options: GlassDialogOptions, dismiss: () -> Unit) {
    if (options.ignoreText == null || options.onIgnore == null) {
        binding.updateIgnoreButton.visibility = View.GONE
        binding.updateIgnoreButton.setOnClickListener(null)
    } else {
        binding.updateIgnoreButton.visibility = View.VISIBLE
        binding.updateIgnoreButton.text = options.ignoreText
        binding.updateIgnoreButton.setOnClickListener {
            options.onIgnore()
            dismiss()
        }
    }
}

private fun DialogAppUpdateBinding.dialogFocusTarget(): View? {
    return when {
        updatePrimaryButton.visibility == View.VISIBLE -> updatePrimaryButton
        updateCloseButton.visibility == View.VISIBLE -> updateCloseButton
        else -> null
    }
}

private fun TextView.setTextOrGone(value: String?) {
    text = value.orEmpty()
    visibility = if (value.isNullOrBlank()) View.GONE else View.VISIBLE
}
