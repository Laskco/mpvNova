package app.mpvnova.player.network

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.R
import app.mpvnova.player.UiFont
import app.mpvnova.player.databinding.DialogNetworkServerBinding
import app.mpvnova.player.resolveAttrOrColor

private const val MAX_PORT = 65_535
private const val DIALOG_WIDTH_FRACTION = 0.72f
private const val DIALOG_MAX_WIDTH_DP = 580

internal object NetworkServerDialog {
    fun show(
        context: Context,
        initial: NetworkServer? = null,
        onSave: (NetworkServer) -> Unit,
    ) {
        val binding = DialogNetworkServerBinding.inflate(LayoutInflater.from(context))
        val isEditing = initial != null && initial.createdAtMs > 0L
        binding.networkDialogTitle.setText(
            if (isEditing) R.string.network_edit_server else R.string.network_add_server,
        )

        var selectedProtocol = initial?.protocol ?: NetworkProtocol.SMB
        applyInitialValues(binding, initial, selectedProtocol)
        applyProtocolVisibility(context, binding, selectedProtocol)
        applySwitchThemeTints(context, binding)

        binding.networkProtoSmb.setOnClickListener {
            selectedProtocol = NetworkProtocol.SMB
            applyProtocolVisibility(context, binding, selectedProtocol)
        }
        binding.networkProtoWebDav.setOnClickListener {
            selectedProtocol = NetworkProtocol.WEBDAV
            if (initial == null) binding.networkSwitchHttps.isChecked = true
            applyProtocolVisibility(context, binding, selectedProtocol)
        }
        binding.networkProtoHttp.setOnClickListener {
            selectedProtocol = NetworkProtocol.HTTP
            if (initial == null) binding.networkSwitchHttps.isChecked = false
            applyProtocolVisibility(context, binding, selectedProtocol)
        }
        binding.networkSwitchGuest.setOnCheckedChangeListener { _, isChecked ->
            binding.networkCredentialsBox.isVisible = !isChecked
        }
        binding.networkSwitchHttps.setOnCheckedChangeListener { _, isChecked ->
            binding.networkSwitchUntrusted.isVisible = isChecked && selectedProtocol != NetworkProtocol.SMB
        }

        val dialog = AlertDialog.Builder(context).setView(binding.root).create()
        binding.networkDialogCancelBtn.setOnClickListener { dialog.dismiss() }
        binding.networkDialogTestBtn.setOnClickListener {
            val candidate = buildServerFromInputs(context, binding, selectedProtocol, initial)
                ?: return@setOnClickListener
            runConnectionTest(context, binding, candidate)
        }
        binding.networkDialogSaveBtn.setOnClickListener {
            val candidate = buildServerFromInputs(context, binding, selectedProtocol, initial)
                ?: return@setOnClickListener
            dialog.dismiss()
            onSave(candidate)
        }

        UiFont.applyToViewTree(binding.root)
        AppearanceTheme.applyTextPaletteToViewTree(binding.root)
        dialog.show()
        dialog.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = context.resources.displayMetrics
            val maxPx = (DIALOG_MAX_WIDTH_DP * dm.density).toInt()
            val widthPx = (dm.widthPixels * DIALOG_WIDTH_FRACTION).toInt().coerceAtMost(maxPx)
            window.setLayout(widthPx, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        val initialFocusView = when (selectedProtocol) {
            NetworkProtocol.SMB -> binding.networkProtoSmb
            NetworkProtocol.WEBDAV -> binding.networkProtoWebDav
            NetworkProtocol.HTTP -> binding.networkProtoHttp
        }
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
        val useHttps = initial?.useHttps ?: (protocol == NetworkProtocol.WEBDAV)
        binding.networkSwitchHttps.isChecked = useHttps
        binding.networkSwitchUntrusted.isChecked = initial?.allowUntrustedCerts == true
        val guest = initial?.guest ?: true
        binding.networkSwitchGuest.isChecked = guest
        binding.networkCredentialsBox.isVisible = !guest
        binding.networkInputUsername.setText(initial?.username.orEmpty())
        binding.networkInputPassword.setText(initial?.password.orEmpty())
        binding.networkInputDomain.setText(initial?.domain.orEmpty())
    }

    private fun applyProtocolVisibility(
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
        )
        chipMap.forEach { (chip, chipProto) ->
            val selected = chipProto == protocol
            chip.isActivated = selected
            chip.setTextColor(if (selected) activeColor else dimColor)
        }
        val isSmb = protocol == NetworkProtocol.SMB
        binding.networkInputShare.isVisible = isSmb
        binding.networkInputDomain.isVisible = isSmb
        binding.networkHttpsRow.isVisible = !isSmb
        binding.networkSwitchUntrusted.isVisible = !isSmb && binding.networkSwitchHttps.isChecked
        binding.networkInputHost.setHint(
            if (isSmb) R.string.network_hint_host_smb else R.string.network_hint_host_http,
        )
    }

    private fun applySwitchThemeTints(context: Context, binding: DialogNetworkServerBinding) {
        val accentHot = resolveAttrOrColor(context, R.attr.mpvAccentHot, R.color.tv_purple_hot)
        val dim = resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
        val thumbTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(accentHot, dim),
        )
        val trackColor = Color.argb(
            SWITCH_TRACK_ALPHA,
            Color.red(accentHot),
            Color.green(accentHot),
            Color.blue(accentHot),
        )
        val trackOff = Color.argb(SWITCH_TRACK_ALPHA, Color.red(dim), Color.green(dim), Color.blue(dim))
        val trackTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(trackColor, trackOff),
        )
        listOf(binding.networkSwitchHttps, binding.networkSwitchUntrusted, binding.networkSwitchGuest).forEach { sw ->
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
        val guest = binding.networkSwitchGuest.isChecked
        val now = System.currentTimeMillis()
        val isSmb = protocol == NetworkProtocol.SMB
        return NetworkServer(
            id = initial?.id ?: java.util.UUID.randomUUID().toString(),
            name = binding.networkInputName.text?.toString().orEmpty().trim(),
            protocol = protocol,
            host = endpoint.host,
            port = endpoint.port,
            share = if (isSmb) endpoint.share else "",
            basePath = endpoint.basePath,
            username = if (guest) "" else binding.networkInputUsername.text?.toString().orEmpty().trim(),
            password = if (guest) "" else binding.networkInputPassword.text?.toString().orEmpty(),
            domain = if (guest || !isSmb) "" else binding.networkInputDomain.text?.toString().orEmpty().trim(),
            guest = guest,
            useHttps = !isSmb && endpoint.useHttps,
            allowUntrustedCerts = !isSmb && endpoint.useHttps && binding.networkSwitchUntrusted.isChecked,
            createdAtMs = initial?.createdAtMs?.takeIf { it > 0L } ?: now,
            lastUsedAtMs = now,
        )
    }

    private fun runConnectionTest(
        context: Context,
        binding: DialogNetworkServerBinding,
        server: NetworkServer,
    ) {
        binding.networkDialogTestBtn.isEnabled = false
        binding.networkTestStatus.isVisible = true
        binding.networkTestStatus.setTextColor(resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim))
        binding.networkTestStatus.setText(R.string.network_testing)
        NetworkRepository.testConnectionAsync(server) { result ->
            binding.networkDialogTestBtn.isEnabled = true
            binding.networkTestStatus.isVisible = true
            val color = if (result.success) {
                resolveAttrOrColor(context, R.attr.mpvAccentHot, R.color.tv_purple_hot)
            } else {
                resolveAttrOrColor(context, R.attr.mpvTextPrimary, R.color.tv_text)
            }
            binding.networkTestStatus.setTextColor(color)
            binding.networkTestStatus.text = result.message
        }
    }

    private const val SWITCH_TRACK_ALPHA = 110
}
