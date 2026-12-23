package app.mpvnova.player.network

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.R
import app.mpvnova.player.UiFont
import app.mpvnova.player.databinding.DialogNetworkServerReorderBinding
import app.mpvnova.player.databinding.DialogNetworkServerReorderRowBinding

private const val REORDER_DIALOG_WIDTH_FRACTION = 0.72f
private const val REORDER_DIALOG_COMPACT_WIDTH_FRACTION = 0.94f
private const val REORDER_COMPACT_WIDTH_THRESHOLD_DP = 600f
private const val REORDER_DIALOG_MAX_WIDTH_DP = 600
private const val REORDER_DISABLED_BUTTON_ALPHA = 0.32f
private const val REORDER_SCROLL_MARGIN_DP = 10

internal object NetworkServerReorderDialog {
    fun show(
        context: Context,
        servers: List<NetworkServer>,
        onOrderChanged: (List<NetworkServer>) -> Unit,
        onDismissed: () -> Unit = {},
    ): AlertDialog {
        val inflater = LayoutInflater.from(context)
        val binding = DialogNetworkServerReorderBinding.inflate(inflater)
        val controller = ReorderRowsController(
            context = context,
            inflater = inflater,
            binding = binding,
            initialServers = servers,
            onOrderChanged = onOrderChanged,
        )
        controller.bindRows()

        val dialog = AlertDialog.Builder(context).setView(binding.root).create()
        binding.networkReorderDoneBtn.setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener { onDismissed() }

        UiFont.applyToViewTree(binding.root)
        AppearanceTheme.applyTextPaletteToViewTree(binding.root)
        dialog.show()
        configureDialogWindow(context, dialog, controller.initialFocusView())
        return dialog
    }

    private fun configureDialogWindow(
        context: Context,
        dialog: AlertDialog,
        initialFocus: View,
    ) {
        dialog.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.decorView.setPadding(0, 0, 0, 0)
            val dm = context.resources.displayMetrics
            val screenWidthDp = dm.widthPixels / dm.density
            val fraction = if (screenWidthDp < REORDER_COMPACT_WIDTH_THRESHOLD_DP) {
                REORDER_DIALOG_COMPACT_WIDTH_FRACTION
            } else {
                REORDER_DIALOG_WIDTH_FRACTION
            }
            val maxPx = (REORDER_DIALOG_MAX_WIDTH_DP * dm.density).toInt()
            val widthPx = (dm.widthPixels * fraction).toInt().coerceAtMost(maxPx)
            window.setLayout(widthPx, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        initialFocus.post { initialFocus.requestFocus() }
    }
}

private class ReorderRowsController(
    private val context: Context,
    private val inflater: LayoutInflater,
    private val binding: DialogNetworkServerReorderBinding,
    initialServers: List<NetworkServer>,
    private val onOrderChanged: (List<NetworkServer>) -> Unit,
) {
    private val order = initialServers.toMutableList()
    private val rowsById = HashMap<String, DialogNetworkServerReorderRowBinding>(order.size)

    fun bindRows() {
        order.forEach { server ->
            val row = DialogNetworkServerReorderRowBinding.inflate(inflater, binding.networkReorderRows, false)
            row.networkReorderBadge.text = server.protocol.badgeLabel
            row.networkReorderName.text = server.displayTitle()
            row.networkReorderDetail.text = server.subtitleSummary()
            row.networkReorderUpBtn.tag = upButtonTag(server.id)
            row.networkReorderDownBtn.tag = downButtonTag(server.id)
            row.networkReorderUpBtn.setOnClickListener { view ->
                moveServer(server.id, -1, view.tag as String)
            }
            row.networkReorderDownBtn.setOnClickListener { view ->
                moveServer(server.id, 1, view.tag as String)
            }
            rowsById[server.id] = row
            binding.networkReorderRows.addView(row.root)
        }
        updateRowsInPlace()
    }

    fun initialFocusView(): View {
        val firstRow = order.firstOrNull()?.let(NetworkServer::id)?.let(rowsById::get)
        return firstRow?.networkReorderDownBtn?.takeIf { it.isEnabled }
            ?: firstRow?.networkReorderUpBtn?.takeIf { it.isEnabled }
            ?: binding.networkReorderDoneBtn
    }

    private fun updateRowsInPlace() {
        val host = binding.networkReorderRows
        order.forEachIndexed { index, server ->
            val row = rowsById[server.id] ?: return@forEachIndexed
            if (host.getChildAt(index) !== row.root) {
                if (row.root.parent === host) host.removeView(row.root)
                host.addView(row.root, index)
            }
            applyMoveButtonState(row.networkReorderUpBtn, enabled = index > 0)
            applyMoveButtonState(row.networkReorderDownBtn, enabled = index < order.lastIndex)
            val nextDownId = if (index == order.lastIndex) R.id.networkReorderDoneBtn else View.NO_ID
            row.networkReorderUpBtn.nextFocusDownId = nextDownId
            row.networkReorderDownBtn.nextFocusDownId = nextDownId
        }
    }

    private fun moveServer(serverId: String, delta: Int, focusTag: String) {
        val from = order.indexOfFirst { it.id == serverId }
        if (from < 0) return
        val to = (from + delta).coerceIn(0, order.lastIndex)
        if (from == to) return
        val moved = order.removeAt(from)
        order.add(to, moved)
        updateRowsInPlace()
        onOrderChanged(order.toList())
        val resolvedFocusTag = when {
            order.size <= 1 -> ""
            delta < 0 && to == 0 -> downButtonTag(serverId)
            delta > 0 && to == order.lastIndex -> upButtonTag(serverId)
            else -> focusTag
        }
        focusAndReveal(serverId, resolvedFocusTag)
    }

    private fun focusAndReveal(serverId: String, focusTag: String) {
        val target = binding.networkReorderRows.findViewWithTag<View>(focusTag)
            ?.takeIf { it.isEnabled && it.isFocusable }
            ?: binding.networkReorderDoneBtn
        target.requestFocus()
        val rowRoot = rowsById[serverId]?.root ?: return
        binding.networkReorderScroll.post {
            val marginPx = (REORDER_SCROLL_MARGIN_DP * context.resources.displayMetrics.density).toInt()
            val rect = Rect(0, -marginPx, rowRoot.width, rowRoot.height + marginPx)
            rowRoot.requestRectangleOnScreen(rect, false)
        }
    }

    private fun applyMoveButtonState(button: View, enabled: Boolean) {
        if (button.isEnabled != enabled) {
            button.isEnabled = enabled
        }
        button.isFocusable = enabled
        button.alpha = if (enabled) 1f else REORDER_DISABLED_BUTTON_ALPHA
    }

    private fun upButtonTag(serverId: String): String = "server:$serverId:up"

    private fun downButtonTag(serverId: String): String = "server:$serverId:down"
}
