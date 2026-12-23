package app.mpvnova.player.network

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.R
import app.mpvnova.player.UiFont
import app.mpvnova.player.databinding.DialogNetworkServerBinding
import app.mpvnova.player.resolveAttrOrColor

private const val MAX_PORT = 65_535
private const val DIALOG_WIDTH_FRACTION = 0.78f
private const val DIALOG_COMPACT_WIDTH_FRACTION = 0.94f
private const val COMPACT_WIDTH_THRESHOLD_DP = 600f
private const val DIALOG_MAX_WIDTH_DP = 640
private const val TESTING_BUTTON_ALPHA = 0.55f

internal object NetworkServerDialog {
    fun show(
        context: Context,
        initial: NetworkServer? = null,
        onSave: (NetworkServer) -> Unit,
    ): AlertDialog {
        val binding = DialogNetworkServerBinding.inflate(LayoutInflater.from(context))
        val isEditing = initial != null && initial.createdAtMs > 0L
        binding.networkDialogTitle.setText(
            if (isEditing) R.string.network_edit_server else R.string.network_add_server,
        )

        var selectedProtocol = initial?.protocol ?: NetworkProtocol.SMB
        applyInitialValues(binding, initial, selectedProtocol)
        applyProtocolVisibility(context, binding, selectedProtocol)
        bindProtocolChips(context, binding, isEditing) { proto ->
            selectedProtocol = proto
        }
        binding.networkSwitchGuest.setOnCheckedChangeListener { _, isChecked ->
            binding.networkCredentialsBox.isVisible = !isChecked
            updateDynamicImeOptions(binding, selectedProtocol)
            updateFocusOrder(binding, selectedProtocol)
        }

        val dialog = AlertDialog.Builder(context).setView(binding.root).create()
        var dismissed = false
        var testing = false
        var testGeneration = 0
        dialog.setOnDismissListener {
            dismissed = true
            testGeneration++
        }
        binding.networkDialogCancelBtn.setOnClickListener { dialog.dismiss() }
        binding.networkDialogTestBtn.setOnClickListener {
            if (testing) return@setOnClickListener
            val candidate = buildServerFromInputs(context, binding, selectedProtocol, initial)
                ?: return@setOnClickListener
            testing = true
            val gen = ++testGeneration
            runConnectionTest(context, binding, candidate) {
                !dismissed && dialog.isShowing && gen == testGeneration
            }.also { onFinishRef ->
                onFinishRef { testing = false }
            }
        }
        binding.networkDialogSaveBtn.setOnClickListener {
            val candidate = buildServerFromInputs(context, binding, selectedProtocol, initial)
                ?: return@setOnClickListener
            dialog.dismiss()
            onSave(candidate)
        }

        UiFont.applyToViewTree(binding.root)
        AppearanceTheme.applyTextPaletteToViewTree(binding.root)
        applySwitchThemeTints(context, binding)
        bindScrollIntoView(binding)
        dialog.show()
        configureDialogWindow(context, dialog, selectedProtocol, binding)
        return dialog
    }

    private fun bindProtocolChips(
        context: Context,
        binding: DialogNetworkServerBinding,
        isEditing: Boolean,
        onProtocolChanged: (NetworkProtocol) -> Unit,
    ) {
        val entries = listOf(
            binding.networkProtoSmb to NetworkProtocol.SMB,
            binding.networkProtoWebDav to NetworkProtocol.WEBDAV,
            binding.networkProtoHttp to NetworkProtocol.HTTP,
            binding.networkProtoFtp to NetworkProtocol.FTP,
            binding.networkProtoSftp to NetworkProtocol.SFTP,
            binding.networkProtoNfs to NetworkProtocol.NFS,
            binding.networkProtoDlna to NetworkProtocol.DLNA,
            binding.networkProtoJellyfin to NetworkProtocol.JELLYFIN,
            binding.networkProtoS3 to NetworkProtocol.S3,
        )
        entries.forEach { (chip, proto) ->
            chip.setOnClickListener {
                onProtocolChanged(proto)
                if (!isEditing) {
                    binding.networkSwitchHttps.isChecked =
                        proto == NetworkProtocol.WEBDAV || proto == NetworkProtocol.S3
                    if (proto == NetworkProtocol.SFTP ||
                        proto == NetworkProtocol.JELLYFIN ||
                        proto == NetworkProtocol.S3
                    ) {
                        binding.networkSwitchGuest.isChecked = false
                    }
                }
                applyProtocolVisibility(context, binding, proto)
            }
        }
    }

    private fun configureDialogWindow(
        context: Context,
        dialog: AlertDialog,
        selectedProtocol: NetworkProtocol,
        binding: DialogNetworkServerBinding,
    ) {
        dialog.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.decorView.setPadding(0, 0, 0, 0)
            @Suppress("DEPRECATION")
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            val dm = context.resources.displayMetrics
            val screenWidthDp = dm.widthPixels / dm.density
            val fraction = if (screenWidthDp < COMPACT_WIDTH_THRESHOLD_DP) {
                DIALOG_COMPACT_WIDTH_FRACTION
            } else {
                DIALOG_WIDTH_FRACTION
            }
            val maxPx = (DIALOG_MAX_WIDTH_DP * dm.density).toInt()
            val widthPx = (dm.widthPixels * fraction).toInt().coerceAtMost(maxPx)
            window.setLayout(widthPx, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        val initialFocusView = protocolChipFor(binding, selectedProtocol)
        initialFocusView.post { initialFocusView.requestFocus() }
    }

    private fun applyInitialValues(
        binding: DialogNetworkServerBinding,
        initial: NetworkServer?,
        protocol: NetworkProtocol,
    ) {
        binding.networkInputName.setText(initial?.name.orEmpty())
        binding.networkInputHost.setText(initial?.host.orEmpty())
        binding.networkInputPort.setText(initial?.port?.toString().orEmpty())
        binding.networkInputShare.setText(initial?.share.orEmpty())
        binding.networkInputPath.setText(initial?.basePath.orEmpty())
        val useHttps = initial?.useHttps ?: (protocol == NetworkProtocol.WEBDAV || protocol == NetworkProtocol.S3)
        binding.networkSwitchHttps.isChecked = useHttps
        val guest = initial?.guest ?: (
            protocol != NetworkProtocol.SFTP &&
                protocol != NetworkProtocol.JELLYFIN &&
                protocol != NetworkProtocol.S3
            )
        binding.networkSwitchGuest.isChecked = guest
        binding.networkCredentialsBox.isVisible = !guest &&
            protocol != NetworkProtocol.NFS &&
            protocol != NetworkProtocol.DLNA
        binding.networkInputUsername.setText(initial?.username.orEmpty())
        binding.networkInputPassword.setText(initial?.password.orEmpty())
        binding.networkInputDomain.setText(initial?.domain.orEmpty())
    }

    private fun applyProtocolVisibility(
        context: Context,
        binding: DialogNetworkServerBinding,
        protocol: NetworkProtocol,
    ) {
        updateProtocolChips(context, binding, protocol)
        val isSmb = protocol == NetworkProtocol.SMB
        val isNfs = protocol == NetworkProtocol.NFS
        val isDlna = protocol == NetworkProtocol.DLNA
        val isS3 = protocol == NetworkProtocol.S3
        val requiresAuth = protocol == NetworkProtocol.SFTP || protocol == NetworkProtocol.JELLYFIN
        val noAuth = isNfs || isDlna
        binding.networkInputShare.isVisible = isSmb || isNfs || isS3
        binding.networkInputDomain.isVisible = isSmb || isS3
        binding.networkHttpsRow.isVisible = supportsTlsToggle(protocol)
        binding.networkSwitchGuest.isVisible = !noAuth && !requiresAuth
        binding.networkCredentialsBox.isVisible = when {
            noAuth -> false
            requiresAuth -> true
            else -> !binding.networkSwitchGuest.isChecked
        }
        applyProtocolHints(binding, protocol)
        updateDynamicImeOptions(binding, protocol)
        updateFocusOrder(binding, protocol)
    }

    private fun updateProtocolChips(
        context: Context,
        binding: DialogNetworkServerBinding,
        protocol: NetworkProtocol,
    ) {
        val activeColor = resolveAttrOrColor(context, R.attr.mpvAccentHot, R.color.tv_purple_hot)
        val dimColor = resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
        val chipMap = listOf(
            binding.networkProtoSmb to NetworkProtocol.SMB,
            binding.networkProtoWebDav to NetworkProtocol.WEBDAV,
            binding.networkProtoHttp to NetworkProtocol.HTTP,
            binding.networkProtoFtp to NetworkProtocol.FTP,
            binding.networkProtoSftp to NetworkProtocol.SFTP,
            binding.networkProtoNfs to NetworkProtocol.NFS,
            binding.networkProtoDlna to NetworkProtocol.DLNA,
            binding.networkProtoJellyfin to NetworkProtocol.JELLYFIN,
            binding.networkProtoS3 to NetworkProtocol.S3,
        )
        chipMap.forEach { (chip, chipProto) ->
            val selected = chipProto == protocol
            chip.isActivated = selected
            chip.setTextColor(if (selected) activeColor else dimColor)
        }
    }

    private fun applyProtocolHints(
        binding: DialogNetworkServerBinding,
        protocol: NetworkProtocol,
    ) {
        val isS3 = protocol == NetworkProtocol.S3
        binding.networkInputShare.setHint(
            when (protocol) {
                NetworkProtocol.NFS -> R.string.network_hint_nfs_export
                NetworkProtocol.S3 -> R.string.network_hint_s3_bucket
                else -> R.string.network_hint_share
            },
        )
        binding.networkInputPath.setHint(
            when (protocol) {
                NetworkProtocol.DLNA -> R.string.network_hint_dlna_path
                NetworkProtocol.S3 -> R.string.network_hint_s3_prefix
                else -> R.string.network_hint_path
            },
        )
        binding.networkInputDomain.setHint(
            if (isS3) R.string.network_hint_s3_region else R.string.network_hint_domain,
        )
        binding.networkSwitchHttps.setText(
            if (protocol == NetworkProtocol.FTP) R.string.network_use_ftps else R.string.network_use_https,
        )
        binding.networkInputUsername.setHint(
            if (isS3) R.string.network_hint_s3_access_key else R.string.network_hint_username,
        )
        binding.networkInputPassword.setHint(
            when (protocol) {
                NetworkProtocol.JELLYFIN -> R.string.network_hint_jellyfin_password
                NetworkProtocol.S3 -> R.string.network_hint_s3_secret_key
                else -> R.string.network_hint_password
            },
        )
        binding.networkInputHost.setHint(hostHintFor(protocol))
    }

    private fun protocolChipFor(
        binding: DialogNetworkServerBinding,
        protocol: NetworkProtocol,
    ): View = when (protocol) {
        NetworkProtocol.SMB -> binding.networkProtoSmb
        NetworkProtocol.WEBDAV -> binding.networkProtoWebDav
        NetworkProtocol.HTTP -> binding.networkProtoHttp
        NetworkProtocol.FTP -> binding.networkProtoFtp
        NetworkProtocol.SFTP -> binding.networkProtoSftp
        NetworkProtocol.NFS -> binding.networkProtoNfs
        NetworkProtocol.DLNA -> binding.networkProtoDlna
        NetworkProtocol.JELLYFIN -> binding.networkProtoJellyfin
        NetworkProtocol.S3 -> binding.networkProtoS3
    }

    private fun updateFocusOrder(
        binding: DialogNetworkServerBinding,
        protocol: NetworkProtocol,
    ) {
        val chips = listOf(
            binding.networkProtoSmb,
            binding.networkProtoWebDav,
            binding.networkProtoHttp,
            binding.networkProtoFtp,
            binding.networkProtoSftp,
            binding.networkProtoNfs,
            binding.networkProtoDlna,
            binding.networkProtoJellyfin,
            binding.networkProtoS3,
        )
        chips.forEachIndexed { index, chip ->
            chip.nextFocusUpId = chip.id
            chip.nextFocusDownId = binding.networkInputName.id
            chip.nextFocusLeftId = chips.getOrNull(index - 1)?.id ?: chip.id
            chip.nextFocusRightId = chips.getOrNull(index + 1)?.id ?: chip.id
        }

        val rows = buildVisibleFocusRows(binding)
        val activeChipId = protocolChipFor(binding, protocol).id
        rows.forEachIndexed { rowIndex, row ->
            val prevRow = rows.getOrNull(rowIndex - 1)
            val nextRow = rows.getOrNull(rowIndex + 1)
            row.forEachIndexed { colIndex, view ->
                view.nextFocusLeftId = row.getOrNull(colIndex - 1)?.id ?: view.id
                view.nextFocusRightId = row.getOrNull(colIndex + 1)?.id ?: view.id
                view.nextFocusUpId = if (prevRow == null) {
                    activeChipId
                } else {
                    targetInAdjacentRow(prevRow, colIndex, row.size)
                }
                view.nextFocusDownId = if (nextRow == null) {
                    view.id
                } else {
                    targetInAdjacentRow(nextRow, colIndex, row.size)
                }
            }
        }
    }

    private fun buildVisibleFocusRows(binding: DialogNetworkServerBinding): List<List<View>> = buildList {
        add(listOf(binding.networkInputName))
        add(listOf(binding.networkInputHost, binding.networkInputPort))
        if (binding.networkInputShare.isVisible) {
            add(listOf(binding.networkInputShare))
        }
        add(listOf(binding.networkInputPath))
        if (binding.networkHttpsRow.isVisible) {
            add(listOf(binding.networkSwitchHttps))
        }
        if (binding.networkSwitchGuest.isVisible) {
            add(listOf(binding.networkSwitchGuest))
        }
        if (binding.networkCredentialsBox.isVisible) {
            add(listOf(binding.networkInputUsername, binding.networkInputPassword))
            if (binding.networkInputDomain.isVisible) {
                add(listOf(binding.networkInputDomain))
            }
        }
        add(
            listOf(
                binding.networkDialogTestBtn,
                binding.networkDialogCancelBtn,
                binding.networkDialogSaveBtn,
            ),
        )
    }

    private fun targetInAdjacentRow(
        targetRow: List<View>,
        fromColIndex: Int,
        fromRowSize: Int,
    ): Int {
        if (targetRow.size == 1 || fromRowSize == 1 || fromColIndex == 0) {
            return targetRow.first().id
        }
        return targetRow.last().id
    }

    private fun supportsTlsToggle(protocol: NetworkProtocol): Boolean = when (protocol) {
        NetworkProtocol.WEBDAV,
        NetworkProtocol.HTTP,
        NetworkProtocol.FTP,
        NetworkProtocol.DLNA,
        NetworkProtocol.JELLYFIN,
        NetworkProtocol.S3,
        -> true
        NetworkProtocol.SMB, NetworkProtocol.SFTP, NetworkProtocol.NFS -> false
    }

    private fun hostHintFor(protocol: NetworkProtocol): Int = when (protocol) {
        NetworkProtocol.SMB -> R.string.network_hint_host_smb
        NetworkProtocol.WEBDAV, NetworkProtocol.HTTP -> R.string.network_hint_host_http
        NetworkProtocol.DLNA -> R.string.network_hint_host_dlna
        NetworkProtocol.JELLYFIN -> R.string.network_hint_host_jellyfin
        NetworkProtocol.S3 -> R.string.network_hint_host_s3
        NetworkProtocol.FTP, NetworkProtocol.SFTP, NetworkProtocol.NFS -> R.string.network_hint_host_ip
    }

    private fun updateDynamicImeOptions(
        binding: DialogNetworkServerBinding,
        protocol: NetworkProtocol,
    ) {
        val guest = binding.networkSwitchGuest.isChecked
        val hasDomainField = protocol == NetworkProtocol.SMB || protocol == NetworkProtocol.S3
        binding.networkInputPath.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            if (guest) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
        binding.networkInputPassword.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            if (hasDomainField) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE
    }

    private fun applySwitchThemeTints(context: Context, binding: DialogNetworkServerBinding) {
        val accentHot = resolveAttrOrColor(context, R.attr.mpvAccentHot, R.color.tv_purple_hot)
        val accentDeep = resolveAttrOrColor(context, R.attr.mpvAccentDeep, R.color.tv_purple_deep)
        val dim = resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
        val disabledThumb = AppearanceTheme.resolveColor(
            context,
            R.attr.mpvSwitchThumbDisabled,
            DEFAULT_DISABLED_SWITCH_THUMB,
        )
        val thumbTint = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled, android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(),
            ),
            intArrayOf(accentDeep, disabledThumb, accentHot, dim),
        )
        val trackColor = Color.argb(
            SWITCH_TRACK_ALPHA,
            Color.red(accentHot),
            Color.green(accentHot),
            Color.blue(accentHot),
        )
        val trackOff = Color.argb(SWITCH_TRACK_ALPHA, Color.red(dim), Color.green(dim), Color.blue(dim))
        val trackDisabledOn = Color.argb(
            SWITCH_DISABLED_ON_TRACK_ALPHA,
            Color.red(accentDeep),
            Color.green(accentDeep),
            Color.blue(accentDeep),
        )
        val trackDisabledOff = Color.argb(
            SWITCH_DISABLED_OFF_TRACK_ALPHA,
            Color.red(dim),
            Color.green(dim),
            Color.blue(dim),
        )
        val trackTint = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled, android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(),
            ),
            intArrayOf(trackDisabledOn, trackDisabledOff, trackColor, trackOff),
        )
        listOf(binding.networkSwitchHttps, binding.networkSwitchGuest).forEach { sw ->
            sw.thumbTintList = thumbTint
            sw.trackTintList = trackTint
        }
    }

    private fun buildServerFromInputs(
        context: Context,
        binding: DialogNetworkServerBinding,
        protocol: NetworkProtocol,
        initial: NetworkServer?,
    ): NetworkServer? {
        val rawHost = binding.networkInputHost.text?.toString().orEmpty().trim()
        if (rawHost.isEmpty()) {
            binding.networkInputHost.error = context.getString(R.string.network_error_host_required)
            binding.networkInputHost.requestFocus()
            return null
        }
        val parsedPort = parseOptionalPort(context, binding) ?: return null
        val endpoint = NetworkRepository.parseUserHostInput(
            protocol = protocol,
            rawHostOrUrl = rawHost,
            explicitPort = parsedPort.takeIf { it > 0 },
            explicitShare = binding.networkInputShare.text?.toString().orEmpty(),
            explicitBasePath = binding.networkInputPath.text?.toString().orEmpty(),
            useHttpsToggle = binding.networkSwitchHttps.isChecked,
        )
        if (endpoint.host.isBlank()) {
            binding.networkInputHost.error = context.getString(R.string.network_error_host_required)
            binding.networkInputHost.requestFocus()
            return null
        }
        if (initial?.credentialUnavailable == true && binding.networkInputPassword.text.isNullOrEmpty() &&
            !binding.networkSwitchGuest.isChecked
        ) {
            binding.networkInputPassword.error = context.getString(R.string.network_password_unavailable)
            binding.networkInputPassword.requestFocus()
            return null
        }
        if (protocol == NetworkProtocol.S3 && !binding.networkSwitchGuest.isChecked) {
            val missing = when {
                binding.networkInputUsername.text.isNullOrBlank() -> binding.networkInputUsername
                binding.networkInputPassword.text.isNullOrBlank() -> binding.networkInputPassword
                else -> null
            }
            if (missing != null) {
                missing.error = context.getString(R.string.network_error_s3_keys_required)
                missing.requestFocus()
                return null
            }
        }
        return assembleNetworkServer(binding, protocol, initial, endpoint)
    }

    private fun parseOptionalPort(context: Context, binding: DialogNetworkServerBinding): Int? {
        val portStr = binding.networkInputPort.text?.toString().orEmpty().trim()
        if (portStr.isEmpty()) return 0
        val portInt = portStr.toIntOrNull()
        if (portInt == null || portInt !in 1..MAX_PORT) {
            binding.networkInputPort.error = context.getString(R.string.network_error_port_invalid)
            binding.networkInputPort.requestFocus()
            return null
        }
        return portInt
    }

    private fun assembleNetworkServer(
        binding: DialogNetworkServerBinding,
        protocol: NetworkProtocol,
        initial: NetworkServer?,
        endpoint: NetworkRepository.ParsedServerEndpoint,
    ): NetworkServer {
        val isSmb = protocol == NetworkProtocol.SMB
        val isNfs = protocol == NetworkProtocol.NFS
        val isS3 = protocol == NetworkProtocol.S3
        val noAuth = isNfs || protocol == NetworkProtocol.DLNA
        val requiresAuth = protocol == NetworkProtocol.SFTP || protocol == NetworkProtocol.JELLYFIN
        val guest = when {
            noAuth -> true
            requiresAuth -> false
            else -> binding.networkSwitchGuest.isChecked
        }
        val now = System.currentTimeMillis()
        return NetworkServer(
            id = initial?.id ?: java.util.UUID.randomUUID().toString(),
            name = binding.networkInputName.text?.toString().orEmpty().trim(),
            protocol = protocol,
            host = endpoint.host,
            port = endpoint.port,
            share = if (isSmb || isNfs || isS3) endpoint.share else "",
            basePath = endpoint.basePath,
            username = if (guest) "" else binding.networkInputUsername.text?.toString().orEmpty().trim(),
            password = if (guest) "" else binding.networkInputPassword.text?.toString().orEmpty(),
            domain = if (guest || (!isSmb && !isS3)) {
                ""
            } else {
                binding.networkInputDomain.text?.toString().orEmpty().trim()
            },
            guest = guest,
            useHttps = supportsTlsToggle(protocol) && endpoint.useHttps,
            createdAtMs = initial?.createdAtMs?.takeIf { it > 0L } ?: now,
            lastUsedAtMs = now,
        )
    }

    private fun runConnectionTest(
        context: Context,
        binding: DialogNetworkServerBinding,
        server: NetworkServer,
        isStillActive: () -> Boolean,
    ): ((() -> Unit) -> Unit) {
        var onDone: (() -> Unit)? = null
        binding.networkDialogTestBtn.alpha = TESTING_BUTTON_ALPHA
        binding.networkTestStatus.isVisible = true
        binding.networkTestStatus.setTextColor(resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim))
        binding.networkTestStatus.setText(R.string.network_testing)
        NetworkRepository.testConnectionAsync(server) { result ->
            onDone?.invoke()
            if (!isStillActive()) return@testConnectionAsync
            binding.networkDialogTestBtn.alpha = 1f
            binding.networkTestStatus.isVisible = true
            val color = if (result.success) {
                resolveAttrOrColor(context, R.attr.mpvAccentHot, R.color.tv_purple_hot)
            } else {
                resolveAttrOrColor(context, R.attr.mpvTextPrimary, R.color.tv_text)
            }
            binding.networkTestStatus.setTextColor(color)
            binding.networkTestStatus.text = result.message
        }
        return { callback -> onDone = callback }
    }

    private fun bindScrollIntoView(binding: DialogNetworkServerBinding) {
        val scroll = binding.networkDialogScroll
        scroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if ((bottom - top) != (oldBottom - oldTop)) {
                scroll.post { ensureFocusedFieldVisible(scroll, immediate = true) }
            }
        }
        val focusTargets = listOf(
            binding.networkProtoSmb,
            binding.networkProtoWebDav,
            binding.networkProtoHttp,
            binding.networkProtoFtp,
            binding.networkProtoSftp,
            binding.networkProtoNfs,
            binding.networkProtoDlna,
            binding.networkProtoJellyfin,
            binding.networkProtoS3,
            binding.networkInputName,
            binding.networkInputHost,
            binding.networkInputPort,
            binding.networkInputShare,
            binding.networkInputPath,
            binding.networkSwitchHttps,
            binding.networkSwitchGuest,
            binding.networkInputUsername,
            binding.networkInputPassword,
            binding.networkInputDomain,
        )
        focusTargets.forEach { target ->
            target.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    scroll.post { ensureFocusedFieldVisible(scroll, immediate = false) }
                }
            }
        }
    }

    private fun ensureFocusedFieldVisible(scroll: ScrollView, immediate: Boolean) {
        val content = scroll.getChildAt(0) as? ViewGroup ?: return
        val focused = scroll.findFocus() ?: return
        if (focused === scroll || focused === content) return
        val rect = Rect(0, 0, focused.width, focused.height)
        val extraPadPx = (SCROLL_FOCUS_MARGIN_DP * scroll.resources.displayMetrics.density).toInt()
        try {
            content.offsetDescendantRectToMyCoords(focused, rect)
        } catch (_: IllegalArgumentException) {
            return
        }
        rect.top = (rect.top - extraPadPx).coerceAtLeast(0)
        rect.bottom = (rect.bottom + extraPadPx).coerceAtMost(content.height)
        scroll.requestChildRectangleOnScreen(content, rect, immediate)
    }

    private const val SCROLL_FOCUS_MARGIN_DP = 10
    private const val SWITCH_TRACK_ALPHA = 110
    private const val SWITCH_DISABLED_ON_TRACK_ALPHA = 76
    private const val SWITCH_DISABLED_OFF_TRACK_ALPHA = 26
    private const val DEFAULT_DISABLED_SWITCH_THUMB = 0xFF606060.toInt()
}
