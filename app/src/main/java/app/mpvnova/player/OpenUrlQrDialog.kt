package app.mpvnova.player

import android.content.Context
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import app.mpvnova.player.databinding.DialogOpenUrlQrBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal class OpenUrlQrDialog(
    private val context: Context,
    private val onSubmission: (LanUrlSubmission) -> Unit,
    private val onDismissed: () -> Unit,
) {
    private var dialog: AlertDialog? = null
    private var binding: DialogOpenUrlQrBinding? = null
    private var server: LanUrlShareServer? = null
    private var qrBitmap: Bitmap? = null

    fun show() {
        val accent = resolveAttrOrColor(context, R.attr.mpvAccentHot, R.color.tv_purple_hot)
        val b = DialogOpenUrlQrBinding.inflate(LayoutInflater.from(context))
        binding = b

        val lanServer = LanUrlShareServer(
            accentColor = accent,
            onSubmission = { submission -> handleSubmission(submission) },
            onCodeRotated = { updated -> renderInfo(updated) },
        )
        server = lanServer
        val info = lanServer.start()
        if (info == null) {
            b.openUrlQrStage.isVisible = false
            b.openUrlQrDesktopUrl.setText(R.string.shell_open_url_qr_offline_title)
            b.openUrlQrCode.text = "--"
            b.openUrlQrStatus.setText(R.string.shell_open_url_qr_offline_body)
            b.openUrlQrRotateBtn.isVisible = false
        } else {
            renderInfo(info)
            b.openUrlQrRotateBtn.setOnClickListener {
                val rotated = server?.rotateCode() ?: return@setOnClickListener
                renderInfo(rotated)
                b.openUrlQrStatus.setText(R.string.shell_open_url_qr_code_refreshed)
            }
        }

        val built = MaterialAlertDialogBuilder(context)
            .setView(b.root)
            .create()
        dialog = built
        b.openUrlQrCloseBtn.setOnClickListener { built.dismiss() }
        built.setOnDismissListener {
            cleanup()
            onDismissed()
        }
        built.show()
        applyShellDialogChrome(built, b)
        b.openUrlQrCloseBtn.post { b.openUrlQrCloseBtn.requestFocus() }
    }

    fun updateStatus(message: String) {
        binding?.openUrlQrStatus?.text = message
    }

    fun dismiss() {
        dialog?.dismiss()
        cleanup()
    }

    private fun handleSubmission(submission: LanUrlSubmission) {
        if (submission.action == LanUrlAction.PLAY) {
            dismiss()
        }
        onSubmission(submission)
    }

    private fun renderInfo(info: LanUrlShareInfo) {
        val b = binding ?: return
        b.openUrlQrDesktopUrl.text = info.desktopUrl
        b.openUrlQrCode.text = info.formattedCode
        val pxSize = QR_BITMAP_SIZE_DP.dpToPx(context).coerceAtLeast(QR_MIN_PX)
        val nextBitmap = QrCodeEncoder.renderBitmap(info.qrUrl, pxSize)
        b.openUrlQrImage.setImageBitmap(nextBitmap)
        qrBitmap?.recycle()
        qrBitmap = nextBitmap
    }

    private fun applyShellDialogChrome(alertDialog: AlertDialog, b: DialogOpenUrlQrBinding) {
        AppearanceTheme.applyDialogShellDepth(context, alertDialog)
        AppearanceTheme.applyDialogBackdropDim(context, alertDialog)
        applyShellTextTreatment(b.root)
        alertDialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            decorView.setPadding(0, 0, 0, 0)
            val widthPx = (context.resources.displayMetrics.widthPixels * DIALOG_WIDTH_FRACTION)
                .toInt()
                .coerceAtMost(DIALOG_MAX_WIDTH_DP.dpToPx(context))
            setLayout(widthPx, WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun cleanup() {
        server?.stop()
        server = null
        binding?.openUrlQrImage?.setImageDrawable(null)
        qrBitmap?.recycle()
        qrBitmap = null
        binding = null
        dialog = null
    }

    private companion object {
        const val QR_BITMAP_SIZE_DP = 180
        const val QR_MIN_PX = 360
        const val DIALOG_WIDTH_FRACTION = 0.68f
        const val DIALOG_MAX_WIDTH_DP = 700
    }
}
