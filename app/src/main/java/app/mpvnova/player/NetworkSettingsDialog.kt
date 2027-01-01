package app.mpvnova.player

import android.app.Activity
import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import app.mpvnova.player.databinding.DialogSettingsInputBinding
import app.mpvnova.player.network.NetworkStreamProxy
import app.mpvnova.player.preferences.SettingsChoiceItem
import app.mpvnova.player.preferences.showSettingsChoiceDialog
import app.mpvnova.player.preferences.styleAsTvPanel

internal fun Context.networkValueLabel(
    setting: NetworkSetting, values: Map<NetworkSetting, String> = networkOverrides(),
): String {
    if (setting == NetworkSetting.PRESET) {
        val bufferingValues = values.filterKeys { it.isBufferingPresetMember }
        val preset = NetworkPreset.entries.firstOrNull { it.values == bufferingValues }
        return getString(preset?.titleRes ?: R.string.network_custom)
    }
    if (setting == NetworkSetting.HTTP_ACCELERATION) {
        return httpAccelerationLabel(values[setting] ?: HTTP_ACCEL_SINGLE)
    }
    return networkNumberLabel(setting, values[setting] ?: NETWORK_DEFAULT)
}

internal fun Context.httpAccelerationLabel(value: String): String = when (value) {
    HTTP_ACCEL_OFF -> getString(R.string.network_http_accel_off)
    HTTP_ACCEL_SINGLE, NETWORK_DEFAULT -> getString(R.string.network_http_accel_single)
    else -> getString(R.string.network_http_accel_parallel, value)
}

internal fun Context.networkNumberLabel(setting: NetworkSetting, value: String): String {
    if (value == NETWORK_DEFAULT) {
        return if (setting == NetworkSetting.PARALLEL_CHUNK) {
            getString(R.string.network_parallel_chunk_auto, defaultParallelChunkMiB())
        } else {
            getString(R.string.network_default)
        }
    }
    return when (setting.unit) {
        NetworkUnit.MIB -> getString(R.string.network_mib_value, value)
        NetworkUnit.KIB -> getString(R.string.network_kib_value, value)
        NetworkUnit.SECONDS -> getString(R.string.network_seconds_value, value)
        NetworkUnit.TOGGLE -> getString(if (value == "yes") R.string.status_on else R.string.status_off)
        NetworkUnit.HTTP_ACCEL -> httpAccelerationLabel(value)
        NetworkUnit.PRESET -> value
    }
}

internal fun Activity.showNetworkSetting(setting: NetworkSetting, onChanged: () -> Unit) {
    if (setting == NetworkSetting.PRESET) {
        showNetworkPresets(onChanged)
        return
    }
    if (setting == NetworkSetting.HTTP_ACCELERATION) {
        showHttpAccelerationChoices(onChanged)
        return
    }
    val values = networkOverrides()
    val budget = networkMemoryBudgetMiB(this)
    val current = values[setting] ?: NETWORK_DEFAULT
    val isParallelChunk = setting == NetworkSetting.PARALLEL_CHUNK
    val autoChunkMiB = defaultParallelChunkMiB(budget)
    val items = mutableListOf(SettingsChoiceItem(
        title = if (isParallelChunk) {
            getString(R.string.network_parallel_chunk_auto, autoChunkMiB)
        } else {
            getString(R.string.network_default)
        },
        detail = if (isParallelChunk) {
            getString(R.string.network_parallel_chunk_auto_summary, autoChunkMiB)
        } else {
            getString(R.string.network_option_default_summary)
        },
        checked = current == NETWORK_DEFAULT,
    ) { saveNetworkValue(setting, NETWORK_DEFAULT, onChanged) })
    val choices = if (setting.unit == NetworkUnit.TOGGLE) listOf("yes", "no") else setting.choices.map(Int::toString)
    choices.forEach { value ->
        val fits = setting == NetworkSetting.PARALLEL_CHUNK || networkValueFits(values + (setting to value), budget)
        items += SettingsChoiceItem(
            title = networkNumberLabel(setting, value),
            detail = if (fits) null else getString(R.string.network_memory_limit, budget),
            checked = current == value,
            enabled = fits,
        ) { saveNetworkValue(setting, value, onChanged) }
    }
    if (setting.unit != NetworkUnit.TOGGLE && setting != NetworkSetting.PARALLEL_CHUNK) {
        items += SettingsChoiceItem(title = getString(R.string.network_custom_value)) {
            showNetworkCustomValue(setting, current, onChanged)
        }
    }
    showSettingsChoiceDialog(getString(setting.titleRes), items, getString(setting.summaryRes))
}

private fun Activity.showHttpAccelerationChoices(onChanged: () -> Unit) {
    val current = networkOverrides()[NetworkSetting.HTTP_ACCELERATION] ?: HTTP_ACCEL_SINGLE
    val items = listOf(
        SettingsChoiceItem(
            title = getString(R.string.network_http_accel_single),
            detail = getString(R.string.network_http_accel_single_summary),
            checked = current == HTTP_ACCEL_SINGLE,
        ) { saveNetworkValue(NetworkSetting.HTTP_ACCELERATION, NETWORK_DEFAULT, onChanged) },
        SettingsChoiceItem(
            title = getString(R.string.network_http_accel_off),
            detail = getString(R.string.network_http_accel_off_summary),
            checked = current == HTTP_ACCEL_OFF,
        ) { saveNetworkValue(NetworkSetting.HTTP_ACCELERATION, HTTP_ACCEL_OFF, onChanged) },
        SettingsChoiceItem(
            title = getString(R.string.network_http_accel_parallel, "2"),
            detail = getString(R.string.network_http_accel_parallel_summary, "2"),
            checked = current == "2",
        ) { saveNetworkValue(NetworkSetting.HTTP_ACCELERATION, "2", onChanged) },
        SettingsChoiceItem(
            title = getString(R.string.network_http_accel_parallel, "3"),
            detail = getString(R.string.network_http_accel_parallel_summary, "3"),
            checked = current == "3",
        ) { saveNetworkValue(NetworkSetting.HTTP_ACCELERATION, "3", onChanged) },
        SettingsChoiceItem(
            title = getString(R.string.network_http_accel_parallel, "4"),
            detail = getString(R.string.network_http_accel_parallel_summary, "4"),
            checked = current == "4",
        ) { saveNetworkValue(NetworkSetting.HTTP_ACCELERATION, "4", onChanged) },
    )
    showSettingsChoiceDialog(
        getString(R.string.network_http_acceleration),
        items,
        getString(R.string.network_http_acceleration_summary),
    )
}

private fun Activity.showNetworkPresets(onChanged: () -> Unit) {
    val current = networkOverrides().filterKeys { it.isBufferingPresetMember }
    val budget = networkMemoryBudgetMiB(this)
    val items = NetworkPreset.entries.map { preset ->
        val fits = networkValueFits(preset.values, budget)
        SettingsChoiceItem(
            title = getString(preset.titleRes),
            detail = getString(preset.summaryRes) +
                if (fits) "" else "\n" + getString(R.string.network_memory_limit, budget),
            checked = current == preset.values,
            enabled = fits,
        ) {
            saveNetworkChange(onChanged) {
                writeNetworkPreset(PreferenceManager.getDefaultSharedPreferences(this), preset)
            }
        }
    }
    showSettingsChoiceDialog(getString(R.string.network_preset), items, getString(R.string.network_preset_summary))
}

private fun Activity.saveNetworkValue(setting: NetworkSetting, value: String, onChanged: () -> Unit) {
    saveNetworkChange(onChanged) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val editor = prefs.edit()
        if (value == NETWORK_DEFAULT) editor.remove(setting.key) else editor.putString(setting.key, value)
        editor.apply()
        if (setting == NetworkSetting.FORWARD || setting == NetworkSetting.BACKWARD) {
            persistClampedBufferOverrides(prefs, networkMemoryBudgetMiB(this))
        }
    }
}

private fun persistClampedBufferOverrides(prefs: android.content.SharedPreferences, budgetMiB: Int) {
    val clamped = readNetworkOverrides(prefs, budgetMiB)
    val editor = prefs.edit()
    var changed = false
    for (target in listOf(NetworkSetting.FORWARD, NetworkSetting.BACKWARD)) {
        val raw = prefs.getStringIfTyped(target.key)
        val clampedValue = clamped[target]
        if (raw != null && clampedValue != null && raw != clampedValue) {
            editor.putString(target.key, clampedValue)
            changed = true
        }
    }
    if (changed) editor.apply()
}

private fun Activity.saveNetworkChange(onChanged: () -> Unit, save: () -> Unit) {
    val before = networkOverrides()
    save()
    val updated = networkOverrides()
    NetworkStreamProxy.setStreamTimeoutSeconds(updated[NetworkSetting.TIMEOUT]?.toIntOrNull())
    NetworkStreamProxy.setHttpAcceleratorConfig(currentHttpAcceleratorConfig(updated))
    if (this is MPVActivity) {
        player.applyNetworkSettings(verify = true)
        if (NetworkSetting.entries.any { it.nextStream && before[it] != updated[it] }) {
            Toast.makeText(this, R.string.network_next_stream_notice, Toast.LENGTH_LONG).show()
        }
    }
    onChanged()
}

private fun Activity.showNetworkCustomValue(setting: NetworkSetting, current: String, onChanged: () -> Unit) {
    val binding = DialogSettingsInputBinding.inflate(layoutInflater)
    binding.inputTitle.setText(setting.titleRes)
    binding.inputTitle.labelFor = binding.inputValue.id
    binding.inputMessage.text = getString(
        R.string.network_value_range,
        networkNumberLabel(setting, setting.minimum.toString()),
        networkNumberLabel(setting, setting.maximum.toString()),
    )
    binding.inputValue.inputType = InputType.TYPE_CLASS_NUMBER
    binding.inputValue.filters = arrayOf(InputFilter.LengthFilter(NETWORK_VALUE_MAX_DIGITS))
    binding.inputValue.setText(current.takeUnless { it == NETWORK_DEFAULT }.orEmpty())
    binding.inputValue.selectAll()
    val dialog = AlertDialog.Builder(this).setView(binding.root).create()
    binding.inputCancelBtn.setOnClickListener { dialog.dismiss() }
    binding.inputOkBtn.setOnClickListener {
        val value = binding.inputValue.text.toString().trim().toIntOrNull()?.toString().orEmpty()
        when {
            !setting.valid(value) -> binding.inputValue.error = binding.inputMessage.text
            !networkValueFits(networkOverrides() + (setting to value), networkMemoryBudgetMiB(this)) ->
                binding.inputValue.error = getString(R.string.network_memory_limit, networkMemoryBudgetMiB(this))
            else -> {
                dialog.dismiss()
                StackedDialogManager.onDialogDismissed(this, dialog)
                saveNetworkValue(setting, value, onChanged)
            }
        }
    }
    val playerActivity = this as? MPVActivity
    val onInputShown = playerActivity?.preparePlayerTextInput(playerActivity.overlayChrome.currentDrawerDialog)
    dialog.show()
    dialog.styleAsTvPanel()
    onInputShown?.invoke(dialog)
    binding.inputValue.requestFocus()
}

private const val NETWORK_VALUE_MAX_DIGITS = 4
