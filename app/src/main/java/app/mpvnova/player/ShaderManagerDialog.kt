package app.mpvnova.player

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import app.mpvnova.player.databinding.DialogShaderManagerBinding
import app.mpvnova.player.databinding.DialogShaderItemBinding
import app.mpvnova.player.preferences.showSettingsConfirmationDialog
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal class ShaderManagerDialog(
    private val activity: AppCompatActivity,
    private val requestImport: ((ShaderImportRequest) -> Unit) -> Unit,
    private val onChanged: () -> Unit,
    private val onDismiss: () -> Unit = {},
) {
    private enum class ShaderFocusTarget { TOGGLE, MOVE_UP, MOVE_DOWN }

    private class ShaderRowHolder(
        val binding: DialogShaderItemBinding,
        var shader: UserShader,
        var suppressCheck: Boolean = false,
    )

    private val binding = DialogShaderManagerBinding.inflate(activity.layoutInflater)
    private val dialog = AlertDialog.Builder(activity).setView(binding.root).create()
    private val rowHolders = mutableMapOf<String, ShaderRowHolder>()
    private var emptyStateView: View? = null

    fun show() {
        bindActions()
        render()
        dialog.setOnDismissListener { onDismiss() }
        if (activity is MPVActivity) {
            activity.showWidePlayerDialog(dialog, SHADER_MANAGER_DIALOG_LAYOUT)
        } else {
            dialog.show()
            AppearanceTheme.applyDialogShellDepth(activity, dialog)
            configureSettingsWindow(dialog.window)
            StackedDialogManager.register(activity, dialog)
        }
        binding.shaderManagerEnabled.post { binding.shaderManagerEnabled.requestFocus() }
    }

    private fun bindActions() {
        UiFont.applyToTextView(binding.shaderManagerEnabled)
        AppearanceTheme.applyTextPalette(binding.shaderManagerEnabled)
        binding.shaderManagerEnabled.setOnCheckedChangeListener(null)
        binding.shaderManagerEnabled.isChecked = UserShaderManager.isEnabled(activity)
        binding.shaderManagerEnabled.setOnCheckedChangeListener { _, checked ->
            UserShaderManager.setEnabled(activity, checked)
            notifyChanged()
            renderStatus()
        }
        binding.shaderManagerAdd.setOnClickListener {
            requestImport { request ->
                if (request.uris.isNotEmpty()) {
                    importShaders(request)
                } else if (dialog.isShowing) {
                    render()
                }
            }
        }
        binding.shaderManagerRefresh.setOnClickListener { refreshFolders() }
        binding.shaderManagerDisableAll.setOnClickListener {
            UserShaderManager.disableAll(activity)
            notifyChanged()
            render()
        }
        binding.shaderManagerDone.setOnClickListener { dialog.dismiss() }
    }

    private fun render(
        focusShaderId: String? = null,
        focusTarget: ShaderFocusTarget = ShaderFocusTarget.TOGGLE,
        fallbackFocus: View? = null,
    ) {
        val shaders = UserShaderManager.shaders(activity)
        if (shaders.isEmpty()) {
            renderEmptyRows()
        } else {
            renderShaderRows(shaders)
        }
        val canDisableAll = shaders.any { it.enabled }
        if (!canDisableAll && binding.shaderManagerDisableAll.hasFocus()) {
            binding.shaderManagerDone.requestFocus()
        }
        binding.shaderManagerDisableAll.isEnabled = canDisableAll
        val canRefresh = UserShaderManager.hasRememberedFolders(activity)
        if (!canRefresh && binding.shaderManagerRefresh.hasFocus()) {
            binding.shaderManagerDone.requestFocus()
        }
        binding.shaderManagerRefresh.isEnabled = canRefresh
        updateActionFocusOrder()
        renderStatus(shaders)
        if (focusShaderId != null) {
            rowHolders[focusShaderId]?.binding?.let { row ->
                val target: View = when (focusTarget) {
                    ShaderFocusTarget.MOVE_UP -> when {
                        row.shaderMoveUp.isEnabled -> row.shaderMoveUp
                        row.shaderMoveDown.isEnabled -> row.shaderMoveDown
                        else -> row.shaderEnabled
                    }
                    ShaderFocusTarget.MOVE_DOWN -> when {
                        row.shaderMoveDown.isEnabled -> row.shaderMoveDown
                        row.shaderMoveUp.isEnabled -> row.shaderMoveUp
                        else -> row.shaderEnabled
                    }
                    ShaderFocusTarget.TOGGLE -> row.shaderEnabled
                }
                target.post { target.requestFocus() }
            } ?: fallbackFocus?.let { target -> target.post { target.requestFocus() } }
        } else if (fallbackFocus != null) {
            fallbackFocus.post { fallbackFocus.requestFocus() }
        }
    }

    private fun renderEmptyRows() {
        rowHolders.clear()
        val emptyView = emptyStateView ?: emptyState().also { emptyStateView = it }
        if (binding.shaderManagerRows.childCount != 1 || binding.shaderManagerRows.getChildAt(0) !== emptyView) {
            binding.shaderManagerRows.removeAllViews()
            binding.shaderManagerRows.addView(emptyView)
        }
    }

    private fun renderShaderRows(shaders: List<UserShader>) {
        emptyStateView?.let { view ->
            if (view.parent === binding.shaderManagerRows) binding.shaderManagerRows.removeView(view)
        }
        val activeIds = shaders.mapTo(HashSet(shaders.size)) { it.id }
        val iterator = rowHolders.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in activeIds) {
                binding.shaderManagerRows.removeView(entry.value.binding.root)
                iterator.remove()
            }
        }
        shaders.forEachIndexed { index, shader ->
            val holder = rowHolders.getOrPut(shader.id) { createRowHolder(shader) }
            bindRowHolder(holder, shader, index, shaders.lastIndex)
            val rowRoot = holder.binding.root
            if (binding.shaderManagerRows.getChildAt(index) !== rowRoot) {
                if (rowRoot.parent === binding.shaderManagerRows) {
                    binding.shaderManagerRows.removeView(rowRoot)
                }
                binding.shaderManagerRows.addView(rowRoot, index)
            }
        }
    }

    private fun createRowHolder(initial: UserShader): ShaderRowHolder {
        val row = DialogShaderItemBinding.inflate(
            activity.layoutInflater,
            binding.shaderManagerRows,
            false,
        )
        val holder = ShaderRowHolder(row, initial)
        UiFont.applyToTextView(row.shaderEnabled)
        AppearanceTheme.applyTextPalette(row.shaderEnabled)
        row.shaderEnabled.setOnCheckedChangeListener { _, checked ->
            if (holder.suppressCheck) return@setOnCheckedChangeListener
            UserShaderManager.setShaderEnabled(activity, holder.shader.id, checked)
            notifyChanged()
            val updated = UserShaderManager.shaders(activity)
            updateActionState(updated)
            renderStatus(updated)
        }
        row.shaderMoveUp.setOnClickListener { moveShader(holder.shader.id, -1) }
        row.shaderMoveDown.setOnClickListener { moveShader(holder.shader.id, 1) }
        row.shaderRemove.setOnClickListener { confirmRemove(holder.shader) }
        return holder
    }

    private fun bindRowHolder(holder: ShaderRowHolder, shader: UserShader, index: Int, lastIndex: Int) {
        holder.shader = shader
        val row = holder.binding
        row.shaderEnabled.setTextIfChanged(shader.displayName)
        if (row.shaderEnabled.isChecked != shader.enabled) {
            holder.suppressCheck = true
            row.shaderEnabled.isChecked = shader.enabled
            holder.suppressCheck = false
        }
        updateMoveButton(row.shaderMoveUp, index > 0)
        updateMoveButton(row.shaderMoveDown, index < lastIndex)
    }

    private fun moveShader(id: String, offset: Int) {
        UserShaderManager.move(activity, id, offset)
        notifyChanged()
        render(
            focusShaderId = id,
            focusTarget = if (offset < 0) ShaderFocusTarget.MOVE_UP else ShaderFocusTarget.MOVE_DOWN,
        )
    }

    private fun updateMoveButton(button: ImageButton, enabled: Boolean) {
        if (button.isEnabled != enabled) button.isEnabled = enabled
        val targetAlpha = if (enabled) 1f else DISABLED_ALPHA
        if (button.alpha != targetAlpha) button.alpha = targetAlpha
    }

    private fun emptyState(): View = TextView(activity).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        setPadding(
            EMPTY_HORIZONTAL_PADDING_DP.dp(),
            EMPTY_VERTICAL_PADDING_DP.dp(),
            EMPTY_HORIZONTAL_PADDING_DP.dp(),
            EMPTY_VERTICAL_PADDING_DP.dp(),
        )
        text = activity.getString(R.string.shader_empty)
        setTextColor(activity.getColor(R.color.tv_text_dim))
        textSize = EMPTY_TEXT_SIZE_SP
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        UiFont.applyToTextView(this)
        AppearanceTheme.applyTextPalette(this)
    }

    private fun confirmRemove(shader: UserShader) {
        activity.showSettingsConfirmationDialog(
            title = activity.getString(R.string.shader_remove_title),
            message = activity.getString(R.string.shader_remove_message, shader.displayName),
            confirmText = activity.getString(R.string.shader_remove),
        ) {
            val previous = UserShaderManager.shaders(activity)
            val removedIndex = previous.indexOfFirst { it.id == shader.id }
            UserShaderManager.remove(activity, shader.id)
            notifyChanged()
            val remaining = UserShaderManager.shaders(activity)
            val nextId = if (remaining.isNotEmpty() && removedIndex >= 0) {
                remaining[removedIndex.coerceAtMost(remaining.lastIndex)].id
            } else {
                null
            }
            render(
                focusShaderId = nextId,
                fallbackFocus = if (nextId == null) binding.shaderManagerAdd else null,
            )
        }
    }

    private fun importShaders(request: ShaderImportRequest) {
        setBusy(true, refreshing = false)
        SHADER_IO_EXECUTOR.execute {
            val result = runCatching {
                UserShaderManager.import(
                    context = activity.applicationContext,
                    uris = request.uris,
                    standalone = request.standalone,
                )
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.onSuccess { imported ->
                    if (imported.changed) notifyChanged()
                    if (!dialog.isShowing) return@onSuccess
                    setBusy(false, refreshing = false)
                    showFeedback(formatImportFeedback(imported))
                    render()
                }.onFailure { error ->
                    if (!dialog.isShowing) return@onFailure
                    setBusy(false, refreshing = false)
                    showFeedback(error.message ?: activity.getString(R.string.shader_import_failed))
                }
            }
        }
    }

    private fun formatImportFeedback(imported: ShaderImportResult): String = when {
        imported.errors.isNotEmpty() -> imported.errors.first()
        imported.updated > 0 -> formatSyncSummary(imported.imported, imported.updated, removed = 0)
        imported.imported > 0 && imported.skipped > 0 -> activity.resources.getQuantityString(
            R.plurals.shader_import_result_with_skipped,
            imported.skipped,
            imported.imported,
            imported.skipped,
        )
        imported.imported > 0 -> activity.resources.getQuantityString(
            R.plurals.shader_import_result,
            imported.imported,
            imported.imported,
        )
        imported.skipped > 0 -> activity.getString(R.string.shader_import_duplicates)
        else -> activity.getString(R.string.shader_import_none)
    }

    private fun refreshFolders() {
        setBusy(true, refreshing = true)
        SHADER_IO_EXECUTOR.execute {
            val result = runCatching {
                UserShaderManager.refreshFolders(activity.applicationContext)
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.onSuccess { refreshed ->
                    if (refreshed.changed) notifyChanged()
                    if (!dialog.isShowing) return@onSuccess
                    setBusy(false, refreshing = true)
                    showFeedback(formatRefreshFeedback(refreshed))
                    val rowsHadFocus = binding.shaderManagerRows.hasFocus()
                    render()
                    if (rowsHadFocus && !binding.shaderManagerRows.hasFocus()) {
                        binding.shaderManagerDone.requestFocus()
                    }
                }.onFailure { error ->
                    if (!dialog.isShowing) return@onFailure
                    setBusy(false, refreshing = true)
                    showFeedback(error.message ?: activity.getString(R.string.shader_refresh_failed))
                }
            }
        }
    }

    private fun formatRefreshFeedback(refreshed: ShaderFolderRefreshResult): String = when {
        refreshed.changed && refreshed.foldersUnavailable > 0 -> activity.getString(
            R.string.shader_refresh_partial,
            formatSyncSummary(refreshed.imported, refreshed.updated, refreshed.removed),
            activity.resources.getQuantityString(
                R.plurals.shader_refresh_unreadable_count,
                refreshed.foldersUnavailable,
                refreshed.foldersUnavailable,
            ),
        )
        refreshed.changed && refreshed.errors.isNotEmpty() -> activity.getString(
            R.string.shader_refresh_partial,
            formatSyncSummary(refreshed.imported, refreshed.updated, refreshed.removed),
            refreshed.errors.first(),
        )
        refreshed.changed -> formatSyncSummary(refreshed.imported, refreshed.updated, refreshed.removed)
        refreshed.foldersUnavailable > 0 -> activity.resources.getQuantityString(
            R.plurals.shader_refresh_unavailable,
            refreshed.foldersUnavailable,
            refreshed.foldersUnavailable,
        )
        refreshed.errors.isNotEmpty() -> refreshed.errors.first()
        else -> activity.getString(R.string.shader_refresh_none)
    }

    private fun formatSyncSummary(added: Int, updated: Int, removed: Int): String {
        val parts = buildList {
            if (added > 0) add(activity.getString(R.string.shader_sync_added, added))
            if (updated > 0) add(activity.getString(R.string.shader_sync_updated, updated))
            if (removed > 0) add(activity.getString(R.string.shader_sync_removed, removed))
        }
        return activity.getString(R.string.shader_sync_summary, parts.joinToString(", "))
    }

    private fun showFeedback(message: String) {
        if (activity is MPVActivity) {
            activity.showToast(activity.getString(R.string.shader_manager_title), message)
        } else {
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun setBusy(busy: Boolean, refreshing: Boolean) {
        if (busy && (
            binding.shaderManagerAdd.hasFocus() ||
                binding.shaderManagerRefresh.hasFocus() ||
                binding.shaderManagerDisableAll.hasFocus()
            )
        ) {
            binding.shaderManagerDone.requestFocus()
        }
        binding.shaderManagerAdd.isEnabled = !busy
        binding.shaderManagerAdd.text = activity.getString(
            if (busy && !refreshing) R.string.shader_importing else R.string.shader_add
        )
        binding.shaderManagerRefresh.isEnabled = !busy && UserShaderManager.hasRememberedFolders(activity)
        binding.shaderManagerRefresh.text = activity.getString(
            if (busy && refreshing) R.string.shader_refreshing else R.string.shader_refresh
        )
        binding.shaderManagerDisableAll.isEnabled = !busy &&
            UserShaderManager.shaders(activity).any { it.enabled }
        updateActionFocusOrder()
    }

    private fun updateActionState(shaders: List<UserShader>) {
        val canDisableAll = shaders.any { it.enabled }
        if (!canDisableAll && binding.shaderManagerDisableAll.hasFocus()) {
            binding.shaderManagerDone.requestFocus()
        }
        binding.shaderManagerDisableAll.isEnabled = canDisableAll
        updateActionFocusOrder()
    }

    private fun updateActionFocusOrder() {
        val buttons = listOf(
            binding.shaderManagerAdd,
            binding.shaderManagerRefresh,
            binding.shaderManagerDisableAll,
            binding.shaderManagerDone,
        ).filter { it.isEnabled }
        buttons.forEachIndexed { index, button ->
            button.nextFocusLeftId = buttons[(index - 1 + buttons.size) % buttons.size].id
            button.nextFocusRightId = buttons[(index + 1) % buttons.size].id
        }
    }

    private fun notifyChanged() {
        onChanged()
    }

    private fun renderStatus(shaders: List<UserShader> = UserShaderManager.shaders(activity)) {
        val active = shaders.count { it.enabled }
        val state = if (UserShaderManager.isEnabled(activity)) {
            activity.getString(R.string.shader_status, active, shaders.size)
        } else {
            activity.getString(R.string.shader_status_manager_off, shaders.size)
        }
        binding.shaderManagerStatus.text = activity.getString(
            R.string.shader_manager_status_text_format,
            state,
            activity.getString(R.string.shader_performance_warning),
        )
    }

    private fun configureSettingsWindow(window: Window?) {
        val metrics = activity.resources.displayMetrics
        val maxWidth = Utils.convertDp(activity, SHADER_MANAGER_DIALOG_LAYOUT.maxWidthDp)
        val maxHeight = Utils.convertDp(activity, SHADER_MANAGER_DIALOG_LAYOUT.maxHeightDp ?: Float.MAX_VALUE)
        window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            decorView.setPadding(0, 0, 0, 0)
            setGravity(Gravity.CENTER)
            setLayout(
                minOf((metrics.widthPixels * SETTINGS_WIDTH_FRACTION).roundToInt(), maxWidth),
                minOf((metrics.heightPixels * SETTINGS_HEIGHT_FRACTION).roundToInt(), maxHeight),
            )
        }
    }

    private fun Int.dp(): Int = (this * activity.resources.displayMetrics.density).roundToInt()

    private companion object {
        const val DISABLED_ALPHA = 0.35f
        const val SETTINGS_WIDTH_FRACTION = 0.64f
        const val SETTINGS_HEIGHT_FRACTION = 0.82f
        const val EMPTY_HORIZONTAL_PADDING_DP = 18
        const val EMPTY_VERTICAL_PADDING_DP = 28
        const val EMPTY_TEXT_SIZE_SP = 13f
        val SHADER_IO_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "mpvNova-shader-io").apply { isDaemon = true }
        }
    }
}

internal val SHADER_MANAGER_DIALOG_LAYOUT = PlayerDialogLayout(
    widthFraction = 0.64f,
    maxWidthDp = 760f,
    heightFraction = 0.86f,
    maxHeightDp = 620f,
)
