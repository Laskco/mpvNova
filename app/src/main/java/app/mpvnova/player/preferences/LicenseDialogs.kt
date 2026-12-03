package app.mpvnova.player.preferences

import android.app.Activity
import android.app.Dialog
import android.graphics.Typeface
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.OneShotPreDrawListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.R
import app.mpvnova.player.StackedDialogManager
import app.mpvnova.player.databinding.DialogSettingsTextViewerBinding
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

private const val TEXT_VIEWER_WIDTH_FRACTION = 0.68f
private const val TEXT_VIEWER_MAX_WIDTH_DP = 760f
private const val TEXT_VIEWER_MAX_HEIGHT_DP = 340f
private const val TEXT_VIEWER_MAX_HEIGHT_FRACTION = 0.52f
private const val FONT_LICENSES_DIR = "font-licenses"
private const val OFL_SUFFIX = "-OFL.txt"

private val LICENSE_IO_EXECUTOR = Executors.newSingleThreadExecutor { task ->
    Thread(task, "mpvNova-license-io").apply { isDaemon = true }
}

internal fun Activity.showOpenSourceLicensesDialog() {
    if (isFinishing || isDestroyed) return
    val items = listOf(
        SettingsChoiceItem(
            title = getString(R.string.support_license_third_party_title),
            detail = getString(R.string.support_license_third_party_detail),
            checked = false,
            onClick = {
                showAssetTextDialog(
                    getString(R.string.support_license_third_party_title),
                    "licenses/THIRD_PARTY_LICENSES.txt",
                )
            },
        ),
        SettingsChoiceItem(
            title = getString(R.string.support_license_gplv3_title),
            detail = getString(R.string.support_license_gplv3_detail),
            checked = false,
            onClick = {
                showAssetTextDialog(
                    getString(R.string.support_license_gplv3_title),
                    "licenses/COPYING.GPLv3",
                )
            },
        ),
        SettingsChoiceItem(
            title = getString(R.string.support_license_mit_title),
            detail = getString(R.string.support_license_mit_detail),
            checked = false,
            onClick = {
                showAssetTextDialog(
                    getString(R.string.support_license_mit_title),
                    "licenses/LICENSE.MIT",
                )
            },
        ),
        SettingsChoiceItem(
            title = getString(R.string.support_license_fonts_title),
            detail = getString(R.string.support_license_fonts_detail),
            checked = false,
            onClick = { showBundledFontLicensesDialog() },
        ),
    )
    showSettingsChoiceDialog(
        title = getString(R.string.pref_open_source_licenses_title),
        items = items,
        message = getString(R.string.support_license_picker_message),
    )
}

internal fun Activity.showPrivacySummaryDialog() {
    showAssetTextDialog(
        getString(R.string.pref_privacy_summary_title),
        "licenses/PRIVACY_SUMMARY.txt",
    )
}

private fun Activity.showBundledFontLicensesDialog() {
    if (isFinishing || isDestroyed) return
    val files = try {
        assets.list(FONT_LICENSES_DIR)
            ?.filter { it.endsWith(OFL_SUFFIX) }
            ?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, ::formatFontLicenseName))
            .orEmpty()
    } catch (_: IOException) {
        emptyList()
    }
    if (files.isEmpty()) {
        Toast.makeText(this, R.string.support_license_load_failed, Toast.LENGTH_SHORT).show()
        return
    }
    val items = files.map { fileName ->
        val fontName = formatFontLicenseName(fileName)
        SettingsChoiceItem(
            title = fontName,
            detail = getString(R.string.support_license_ofl_badge),
            checked = false,
            onClick = { showAssetTextDialog(fontName, "$FONT_LICENSES_DIR/$fileName") },
        )
    }
    showSettingsChoiceDialog(
        title = getString(R.string.support_license_fonts_title),
        items = items,
    )
}

private fun formatFontLicenseName(fileName: String): String {
    val base = fileName.removeSuffix(OFL_SUFFIX).replace('-', ' ')
    return if (base == "AtkinsonHyperlegible") "Atkinson Hyperlegible" else base
}

private fun Activity.showAssetTextDialog(title: CharSequence, assetPath: String) {
    if (isFinishing || isDestroyed) return
    val binding = DialogSettingsTextViewerBinding.inflate(LayoutInflater.from(this))
    binding.viewerTitle.text = title
    binding.viewerBody.typeface = Typeface.MONOSPACE
    binding.viewerBody.setText(R.string.support_license_loading)
    val metrics = resources.displayMetrics
    val maxHeightDpPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        TEXT_VIEWER_MAX_HEIGHT_DP,
        metrics,
    ).toInt()
    binding.viewerScroll.maxHeightPx = minOf(
        maxHeightDpPx,
        (metrics.heightPixels * TEXT_VIEWER_MAX_HEIGHT_FRACTION).toInt(),
    )
    val dialog = AlertDialog.Builder(this).setView(binding.root).create()
    binding.viewerCloseBtn.setOnClickListener { dialog.dismiss() }
    dialog.dismissOnHostDestroy(this)
    dialog.show()
    dialog.styleAsWideTvTextPanel()
    binding.viewerScroll.post { binding.viewerScroll.requestFocus() }
    loadAssetTextAsync(
        assetPath = assetPath,
        dialog = dialog,
        bodyView = binding.viewerBody,
        scrollView = binding.viewerScroll,
        closeButton = binding.viewerCloseBtn,
    )
}

private fun Activity.loadAssetTextAsync(
    assetPath: String,
    dialog: Dialog,
    bodyView: TextView,
    scrollView: ScrollView,
    closeButton: View,
) {
    val activityRef = WeakReference(this)
    val dialogRef = WeakReference(dialog)
    val bodyRef = WeakReference(bodyView)
    val scrollRef = WeakReference(scrollView)
    val closeRef = WeakReference(closeButton)
    val appAssets = applicationContext.assets
    val fallbackError = getString(R.string.support_license_load_failed)
    LICENSE_IO_EXECUTOR.execute {
        val text = try {
            appAssets.open(assetPath).bufferedReader().use { it.readText() }
        } catch (_: IOException) {
            fallbackError
        }
        val host = activityRef.get() ?: return@execute
        host.runOnUiThread {
            val activeDialog = dialogRef.get() ?: return@runOnUiThread
            val activeBody = bodyRef.get() ?: return@runOnUiThread
            if (host.isFinishing || host.isDestroyed || !activeDialog.isShowing) return@runOnUiThread
            activeBody.text = text
            updateViewerFocusAfterLoad(scrollRef, closeRef)
        }
    }
}

private fun updateViewerFocusAfterLoad(
    scrollRef: WeakReference<ScrollView>,
    closeRef: WeakReference<View>,
) {
    val scroll = scrollRef.get() ?: return
    OneShotPreDrawListener.add(scroll) {
        val activeScroll = scrollRef.get() ?: return@add
        if (!activeScroll.isAttachedToWindow) return@add
        if (!activeScroll.canScrollVertically(1)) {
            activeScroll.isFocusable = false
            closeRef.get()?.requestFocus()
        }
    }
}

private fun Dialog.dismissOnHostDestroy(activity: Activity) {
    val lifecycle = (activity as? LifecycleOwner)?.lifecycle ?: return
    val dialogRef = WeakReference(this)
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) {
            dialogRef.get()?.dismiss()
        }
    }
    lifecycle.addObserver(observer)
    setOnDismissListener { lifecycle.removeObserver(observer) }
}

private fun Dialog.styleAsWideTvTextPanel() {
    AppearanceTheme.applyDialogShellDepth(context, this)
    val metrics = context.resources.displayMetrics
    val maxWidthPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        TEXT_VIEWER_MAX_WIDTH_DP,
        metrics,
    ).toInt()
    window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        decorView.setPadding(0, 0, 0, 0)
        setLayout(
            minOf((metrics.widthPixels * TEXT_VIEWER_WIDTH_FRACTION).toInt(), maxWidthPx),
            WindowManager.LayoutParams.WRAP_CONTENT,
        )
    }
    StackedDialogManager.register(context, this)
}
