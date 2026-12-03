package app.mpvnova.player

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.isVisible
import app.mpvnova.player.databinding.DialogSubDelayPanelBinding

internal data class SubDelayHudState(
    val primaryDelayMs: Long,
    val secondaryDelayMs: Long?,
    val rememberedPrimaryDelayMs: Long,
    val rememberedSecondaryDelayMs: Long,
    val hasSeriesKey: Boolean,
    val savedSeriesDelay: SavedSeriesSubDelay?,
    val voiceHeardMarked: Boolean,
    val textSeenMarked: Boolean,
    val autoSyncAvailable: Boolean = false,
    val isPaused: Boolean = false,
)

internal class SubDelayPanelDialog {
    private lateinit var binding: DialogSubDelayPanelBinding
    var onPrimaryAdjust: ((Long) -> Unit)? = null
    var onSecondaryAdjust: ((Long) -> Unit)? = null
    var onPlayPause: (() -> Unit)? = null
    var onReset: (() -> Unit)? = null
    var onSyncNow: (() -> Unit)? = null
    var onVoiceHeard: (() -> Unit)? = null
    var onTextSeen: (() -> Unit)? = null
    var onAutoSync: (() -> Unit)? = null
    var onSaveSeries: (() -> Unit)? = null
    var onRemember: (() -> Unit)? = null
    var onClearRemembered: (() -> Unit)? = null
    var onClose: (() -> Unit)? = null

    fun buildView(layoutInflater: LayoutInflater): View {
        if (::binding.isInitialized) {
            binding.root.detachFromParent()
            return binding.root
        }
        binding = DialogSubDelayPanelBinding.inflate(layoutInflater)
        UiFont.applyToViewTree(binding.root)
        binding.subDelayPrimaryCoarseMinusBtn.setOnClickListener { onPrimaryAdjust?.invoke(-SUB_DELAY_COARSE_STEP_MS) }
        binding.subDelayPrimaryMinusBtn.setOnClickListener { onPrimaryAdjust?.invoke(-SUB_DELAY_STEP_MS) }
        binding.subDelayPrimaryPlusBtn.setOnClickListener { onPrimaryAdjust?.invoke(SUB_DELAY_STEP_MS) }
        binding.subDelayPrimaryCoarsePlusBtn.setOnClickListener { onPrimaryAdjust?.invoke(SUB_DELAY_COARSE_STEP_MS) }
        binding.subDelaySecondaryCoarseMinusBtn.setOnClickListener {
            onSecondaryAdjust?.invoke(-SUB_DELAY_COARSE_STEP_MS)
        }
        binding.subDelaySecondaryMinusBtn.setOnClickListener { onSecondaryAdjust?.invoke(-SUB_DELAY_STEP_MS) }
        binding.subDelaySecondaryPlusBtn.setOnClickListener { onSecondaryAdjust?.invoke(SUB_DELAY_STEP_MS) }
        binding.subDelaySecondaryCoarsePlusBtn.setOnClickListener {
            onSecondaryAdjust?.invoke(SUB_DELAY_COARSE_STEP_MS)
        }
        binding.subDelayPlayPauseBtn.setOnClickListener { onPlayPause?.invoke() }
        binding.subDelayResetBtn.setOnClickListener { onReset?.invoke() }
        binding.subDelaySyncNowBtn.setOnClickListener { onSyncNow?.invoke() }
        binding.subDelayVoiceHeardBtn.setOnClickListener { onVoiceHeard?.invoke() }
        binding.subDelayTextSeenBtn.setOnClickListener { onTextSeen?.invoke() }
        binding.subDelayAutoSyncBtn.setOnClickListener { onAutoSync?.invoke() }
        binding.subDelaySaveSeriesBtn.setOnClickListener { onSaveSeries?.invoke() }
        binding.subDelayRememberBtn.setOnClickListener { onRemember?.invoke() }
        binding.subDelayClearRememberBtn.setOnClickListener { onClearRemembered?.invoke() }
        binding.subDelayCloseBtn.setOnClickListener { onClose?.invoke() }
        return binding.root
    }

    fun requestInitialFocus() {
        if (::binding.isInitialized) {
            binding.subDelayPrimaryMinusBtn.post { binding.subDelayPrimaryMinusBtn.requestFocus() }
        }
    }

    fun updatePlaybackPaused(paused: Boolean) {
        if (!::binding.isInitialized) return
        binding.subDelayPlayPauseBtn.setText(if (paused) R.string.btn_play else R.string.btn_pause)
        binding.subDelayPlayPauseBtn.isActivated = paused
    }

    fun update(state: SubDelayHudState) {
        val context = binding.root.context
        updatePlaybackPaused(state.isPaused)
        binding.subDelayPrimaryValue.text = formatAudioDelayMs(state.primaryDelayMs)
        binding.subDelaySecondaryRow.isVisible = state.secondaryDelayMs != null
        if (state.secondaryDelayMs != null) {
            binding.subDelaySecondaryValue.text = formatAudioDelayMs(state.secondaryDelayMs)
        }
        binding.subDelaySaveSeriesBtn.isVisible = state.hasSeriesKey
        binding.subDelaySaveSeriesBtn.isActivated = state.savedSeriesDelay != null
        binding.subDelayAutoSyncBtn.isVisible = state.autoSyncAvailable
        val hasSavedGlobal = state.rememberedPrimaryDelayMs != 0L || state.rememberedSecondaryDelayMs != 0L
        val hasSavedAny = state.savedSeriesDelay != null || hasSavedGlobal
        val clearHadFocus = binding.subDelayClearRememberBtn.hasFocus()
        binding.subDelayClearRememberBtn.isVisible = hasSavedAny
        if (!hasSavedAny && clearHadFocus) {
            binding.subDelayRememberBtn.requestFocus()
        }
        binding.subDelayRememberSummary.text = formatSavedSummary(context, state)
        binding.subDelayVoiceHeardBtn.isActivated = state.voiceHeardMarked
        binding.subDelayTextSeenBtn.isActivated = state.textSeenMarked
        binding.subDelaySyncSummary.setText(
            when {
                state.voiceHeardMarked && !state.textSeenMarked -> R.string.sub_delay_sync_waiting_text
                state.textSeenMarked && !state.voiceHeardMarked -> R.string.sub_delay_sync_waiting_voice
                else -> R.string.sub_delay_sync_hint
            },
        )
    }

    private fun formatSavedSummary(context: Context, state: SubDelayHudState): String {
        val series = state.savedSeriesDelay
        return when {
            series != null && series.secondaryMs != 0L -> context.getString(
                R.string.sub_delay_series_saved_summary_dual,
                formatAudioDelayMs(series.primaryMs),
                formatAudioDelayMs(series.secondaryMs),
            )
            series != null -> context.getString(
                R.string.sub_delay_series_saved_summary,
                formatAudioDelayMs(series.primaryMs),
            )
            state.rememberedPrimaryDelayMs == 0L && state.rememberedSecondaryDelayMs == 0L ->
                context.getString(R.string.delay_remember_not_set)
            state.rememberedSecondaryDelayMs != 0L -> context.getString(
                R.string.sub_delay_remember_saved_dual,
                formatAudioDelayMs(state.rememberedPrimaryDelayMs),
                formatAudioDelayMs(state.rememberedSecondaryDelayMs),
            )
            else -> context.getString(
                R.string.delay_remember_saved,
                formatAudioDelayMs(state.rememberedPrimaryDelayMs),
            )
        }
    }
}
