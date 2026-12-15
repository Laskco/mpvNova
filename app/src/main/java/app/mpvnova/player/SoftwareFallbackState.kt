package app.mpvnova.player

import android.content.Context
import android.content.SharedPreferences
import android.view.LayoutInflater
import android.view.View
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager
import app.mpvnova.player.databinding.DialogPlayerShieldFallbackBinding
import app.mpvnova.player.databinding.DialogShieldFallbackItemBinding

internal data class SoftwareFallbackState(
    val mpeg2: Boolean,
    val mpeg4: Boolean,
    val interlaced: Boolean,
)

private data class SoftwareFallbackItem(
    val prefKey: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val descRes: Int,
    val read: (SoftwareFallbackState) -> Boolean,
    val update: (SoftwareFallbackState, Boolean) -> SoftwareFallbackState,
)

private val SOFTWARE_FALLBACK_ITEMS = listOf(
    SoftwareFallbackItem(
        prefKey = PREF_MPEG2_SOFTWARE_FALLBACK,
        titleRes = R.string.software_fallback_mpeg2_title,
        descRes = R.string.software_fallback_mpeg2_desc,
        read = { it.mpeg2 },
        update = { state, enabled -> state.copy(mpeg2 = enabled) },
    ),
    SoftwareFallbackItem(
        prefKey = PREF_MPEG4_SOFTWARE_FALLBACK,
        titleRes = R.string.software_fallback_mpeg4_title,
        descRes = R.string.software_fallback_mpeg4_desc,
        read = { it.mpeg4 },
        update = { state, enabled -> state.copy(mpeg4 = enabled) },
    ),
    SoftwareFallbackItem(
        prefKey = PREF_INTERLACED_SOFTWARE_FALLBACK,
        titleRes = R.string.software_fallback_interlaced_title,
        descRes = R.string.software_fallback_interlaced_desc,
        read = { it.interlaced },
        update = { state, enabled -> state.copy(interlaced = enabled) },
    ),
)

internal fun SharedPreferences.readSoftwareFallbackState(): SoftwareFallbackState =
    SoftwareFallbackState(
        mpeg2 = mpeg2SoftwareFallbackEnabled(),
        mpeg4 = mpeg4SoftwareFallbackEnabled(),
        interlaced = interlacedSoftwareFallbackEnabled(),
    )

internal fun softwareFallbackDetailSummary(context: Context, state: SoftwareFallbackState): String {
    val active = buildList {
        if (state.mpeg2) add(context.getString(R.string.software_fallback_mpeg2_short))
        if (state.mpeg4) add(context.getString(R.string.software_fallback_mpeg4_short))
        if (state.interlaced) add(context.getString(R.string.software_fallback_interlaced_short))
    }
    return if (active.isEmpty()) {
        context.getString(R.string.status_off)
    } else {
        active.joinToString(" · ")
    }
}

internal fun softwareFallbackCompactValue(context: Context, state: SoftwareFallbackState): String {
    val active = buildList {
        if (state.mpeg2) add(context.getString(R.string.software_fallback_mpeg2_short))
        if (state.mpeg4) add(context.getString(R.string.software_fallback_mpeg4_short))
        if (state.interlaced) add(context.getString(R.string.software_fallback_interlaced_short))
    }
    return when (active.size) {
        0 -> context.getString(R.string.status_off)
        1 -> active.first()
        SOFTWARE_FALLBACK_ITEMS.size -> context.getString(R.string.software_fallback_all_on)
        else -> context.getString(R.string.software_fallback_count, active.size, SOFTWARE_FALLBACK_ITEMS.size)
    }
}

internal fun inflateSoftwareFallbacksPanel(
    context: Context,
    onDone: () -> Unit,
    onStateChanged: (SoftwareFallbackState) -> Unit,
): DialogPlayerShieldFallbackBinding {
    val inflater = LayoutInflater.from(context)
    val binding = DialogPlayerShieldFallbackBinding.inflate(inflater)
    val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    var state = prefs.readSoftwareFallbackState()

    binding.fallbackTitle.setText(R.string.pref_software_fallbacks_title)
    binding.fallbackHeader.setText(R.string.pref_software_fallbacks_dialog_summary)
    binding.cancelBtn.setText(R.string.dialog_done)
    binding.cancelBtn.setOnClickListener { onDone() }

    SOFTWARE_FALLBACK_ITEMS.forEach { item ->
        val row = DialogShieldFallbackItemBinding.inflate(inflater, binding.fallbackOptions, false)
        row.fallbackTitle.setText(item.titleRes)
        row.fallbackDesc.setText(item.descRes)
        fun bindChecked(enabled: Boolean) {
            row.fallbackCheck.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
            row.root.isActivated = enabled
        }
        bindChecked(item.read(state))
        row.root.setOnClickListener {
            val nextEnabled = !item.read(state)
            state = item.update(state, nextEnabled)
            prefs.edit().putBoolean(item.prefKey, nextEnabled).apply()
            bindChecked(nextEnabled)
            onStateChanged(state)
        }
        binding.fallbackOptions.addView(row.root)
    }
    UiFont.applyToViewTree(binding.root)
    AppearanceTheme.applyTextPaletteToViewTree(binding.root)
    return binding
}
