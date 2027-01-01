package app.mpvnova.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.DialogSettingOptionItemBinding
import app.mpvnova.player.databinding.DialogVideoProcessingBinding

private const val VIDEO_PROCESSING_ROW_TITLE_LINES = 2
private const val VIDEO_PROCESSING_ROW_DETAIL_LINES = 3
private const val VIDEO_PROCESSING_LIST_VIEW_CACHE_SIZE = 10

private val GPU_NEXT_UNSUPPORTED_SPATIAL_SCALERS = setOf(
    "ewa_lanczossoft",
    "haasnsoft",
    "bartlett",
    "tukey",
)

private val TEMPORAL_FILTER_DETAIL_RES = mapOf(
    "oversample" to R.string.video_filter_temporal_oversample_detail,
    "linear" to R.string.video_filter_temporal_linear_detail,
    "catmull_rom" to R.string.video_filter_temporal_catmull_rom_detail,
    "mitchell" to R.string.video_filter_temporal_mitchell_detail,
    "gaussian" to R.string.video_filter_temporal_gaussian_detail,
    "bicubic" to R.string.video_filter_temporal_bicubic_detail,
)

private val SPATIAL_FILTER_DETAIL_RES = mapOf(
    "bilinear" to R.string.video_filter_bilinear_detail,
    "bicubic_fast" to R.string.video_filter_bicubic_fast_detail,
    "oversample" to R.string.video_filter_oversample_detail,
    "spline16" to R.string.video_filter_spline16_detail,
    "spline36" to R.string.video_filter_spline36_detail,
    "spline64" to R.string.video_filter_spline64_detail,
    "sinc" to R.string.video_filter_sinc_detail,
    "lanczos" to R.string.video_filter_lanczos_detail,
    "ginseng" to R.string.video_filter_ginseng_detail,
    "jinc" to R.string.video_filter_jinc_detail,
    "ewa_lanczos" to R.string.video_filter_ewa_lanczos_detail,
    "ewa_hanning" to R.string.video_filter_ewa_hanning_detail,
    "ewa_ginseng" to R.string.video_filter_ewa_ginseng_detail,
    "ewa_lanczossharp" to R.string.video_filter_ewa_lanczossharp_detail,
    "ewa_lanczos4sharpest" to R.string.video_filter_ewa_lanczos4sharpest_detail,
    "ewa_lanczossoft" to R.string.video_filter_ewa_lanczossoft_detail,
    "haasnsoft" to R.string.video_filter_haasnsoft_detail,
    "bicubic" to R.string.video_filter_bicubic_detail,
    "hermite" to R.string.video_filter_hermite_detail,
    "catmull_rom" to R.string.video_filter_catmull_rom_detail,
    "mitchell" to R.string.video_filter_mitchell_detail,
    "robidoux" to R.string.video_filter_robidoux_detail,
    "robidouxsharp" to R.string.video_filter_robidouxsharp_detail,
    "ewa_robidoux" to R.string.video_filter_ewa_robidoux_detail,
    "ewa_robidouxsharp" to R.string.video_filter_ewa_robidouxsharp_detail,
    "box" to R.string.video_filter_box_detail,
    "nearest" to R.string.video_filter_nearest_detail,
    "triangle" to R.string.video_filter_triangle_detail,
    "gaussian" to R.string.video_filter_gaussian_detail,
    "bartlett" to R.string.video_filter_bartlett_detail,
    "cosine" to R.string.video_filter_cosine_detail,
    "tukey" to R.string.video_filter_tukey_detail,
    "hamming" to R.string.video_filter_hamming_detail,
    "quadric" to R.string.video_filter_quadric_detail,
    "welch" to R.string.video_filter_welch_detail,
    "kaiser" to R.string.video_filter_kaiser_detail,
    "blackman" to R.string.video_filter_blackman_detail,
    "sphinx" to R.string.video_filter_sphinx_detail,
)

internal data class PlayerPanelChoice(
    val value: String,
    val title: String,
    val detail: String = "",
)

internal fun MPVActivity.pickVideoScaler(setting: VideoScalerSetting) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val selected = prefs.getString(setting.preferenceKey, VIDEO_PROCESSING_DEFAULT_VALUE)
        .orEmpty()
    val usingGpuNext = (mpvGetPropertyString("current-vo")?.takeIf { it.isNotBlank() } ?: player.requestedVideoOutput)
        .trim()
        .lowercase()
        .startsWith(MPV_VIEW_VO_GPU_NEXT)
    val choices = buildList {
        add(
            PlayerPanelChoice(
                VIDEO_PROCESSING_DEFAULT_VALUE,
                getString(R.string.video_processing_default),
                getString(R.string.video_processing_default_detail),
            )
        )
        resources.getStringArray(setting.entriesRes).forEach { value ->
            val unsupportedOnGpuNext = setting != VideoScalerSetting.TEMPORAL &&
                usingGpuNext &&
                value in GPU_NEXT_UNSUPPORTED_SPATIAL_SCALERS &&
                value != selected
            if (!unsupportedOnGpuNext) {
                add(
                    PlayerPanelChoice(
                        value,
                        value.videoFilterDisplayName(),
                        getString(value.videoFilterDetailRes(setting)),
                    )
                )
            }
        }
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_processing,
        titleRes = setting.titleRes,
        summaryRes = setting.summaryRes,
        choices = choices,
        selectedValue = selected,
    ) { value -> setVideoScaler(setting, value) }
}

internal fun MPVActivity.pickVideoDebanding() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val selected = prefs.getString("video_debanding", VIDEO_PROCESSING_DEFAULT_VALUE).orEmpty()
    val choices = listOf(
        PlayerPanelChoice(
            VIDEO_PROCESSING_DEFAULT_VALUE,
            getString(R.string.video_processing_disabled),
            getString(R.string.video_processing_deband_disabled_detail),
        ),
        PlayerPanelChoice(
            "gradfun",
            getString(R.string.video_processing_deband_cpu),
            getString(R.string.video_processing_deband_cpu_detail),
        ),
        PlayerPanelChoice(
            "gpu",
            getString(R.string.video_processing_deband_gpu),
            getString(R.string.video_processing_deband_gpu_detail),
        ),
    )
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_processing,
        titleRes = R.string.pref_video_debanding_title,
        summaryRes = R.string.pref_video_debanding_summary,
        choices = choices,
        selectedValue = selected,
    ) { value -> setVideoDebanding(value) }
}

internal fun MPVActivity.pickVideoDeinterlacing() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val selected = prefs.videoDeinterlaceMode()
    val choices = VideoDeinterlaceMode.entries.map { mode ->
        PlayerPanelChoice(
            value = mode.prefValue,
            title = getString(mode.titleRes),
            detail = getString(mode.detailRes),
        )
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_processing,
        titleRes = R.string.pref_video_deinterlace_title,
        summaryRes = R.string.pref_video_deinterlace_summary,
        choices = choices,
        selectedValue = selected.prefValue,
    ) { value -> setVideoDeinterlace(VideoDeinterlaceMode.fromPref(value)) }
}

internal fun MPVActivity.pickVideoInterpolation() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val enabled = prefs.getBoolean("video_interpolation", false)
    val sync = prefs.getString("video_sync", getString(R.string.pref_video_interpolation_sync_default))
        ?: getString(R.string.pref_video_interpolation_sync_default)
    val selected = if (enabled && sync.startsWith("display-")) sync else VIDEO_PROCESSING_OFF_VALUE
    val choices = buildList {
        add(
            PlayerPanelChoice(
                VIDEO_PROCESSING_OFF_VALUE,
                getString(R.string.video_processing_disabled),
                getString(R.string.video_processing_interpolation_disabled_detail),
            )
        )
        resources.getStringArray(R.array.video_sync)
            .filter { it.startsWith("display-") }
            .forEach { mode ->
                add(
                    PlayerPanelChoice(
                        mode,
                        mode.videoFilterDisplayName(),
                        getString(mode.interpolationModeDetailRes()),
                    )
                )
            }
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_processing,
        titleRes = R.string.pref_video_interpolation_title,
        summaryRes = R.string.pref_video_interpolation_message,
        choices = choices,
        selectedValue = selected,
    ) { value -> setVideoInterpolation(value) }
}

internal fun MPVActivity.ensureChoicePanelBinding(): DialogVideoProcessingBinding =
    dialogCache.choicePanelBinding ?: DialogVideoProcessingBinding.inflate(layoutInflater).also {
        configureChoicePanelListOnce(it)
        dialogCache.choicePanelBinding = it
    }

private fun MPVActivity.acquireChoicePanelBinding(): DialogVideoProcessingBinding {
    val cached = dialogCache.choicePanelBinding
    return if (cached == null) {
        ensureChoicePanelBinding()
    } else if (!cached.root.isAttachedToWindow) {
        cached.root.detachFromParent()
        cached
    } else {
        DialogVideoProcessingBinding.inflate(layoutInflater).also(::configureChoicePanelListOnce)
    }
}

private fun configureChoicePanelListOnce(binding: DialogVideoProcessingBinding) {
    binding.videoProcessingList.apply {
        itemAnimator = null
        setHasFixedSize(true)
        setItemViewCacheSize(VIDEO_PROCESSING_LIST_VIEW_CACHE_SIZE)
    }
    TvScrollbars.bind(binding.videoProcessingList, binding.videoProcessingScrollbarThumb)
}

internal fun MPVActivity.openPlayerChoicePanel(
    @StringRes eyebrowRes: Int,
    @StringRes titleRes: Int,
    @StringRes summaryRes: Int,
    choices: List<PlayerPanelChoice>,
    selectedValue: String,
    chrome: PlayerDialogChrome = PlayerDialogChrome.HIDE_ALL,
    dismissOnSelection: Boolean = false,
    refreshFontOnChange: Boolean = false,
    initialFocusValue: String? = null,
    suppressDrawerReopenFor: (String) -> Boolean = { false },
    onDismissReturn: (() -> Unit)? = null,
    onSelected: (String) -> Unit,
) {
    val restore = keepPlaybackForDialog()
    val binding = acquireChoicePanelBinding()
    lateinit var dialog: AlertDialog
    var suppressDrawerReopen = false
    binding.videoProcessingEyebrow.setText(eyebrowRes)
    binding.videoProcessingTitle.setText(titleRes)
    binding.videoProcessingSummary.setText(summaryRes)
    binding.videoProcessingScroll.visibility = View.GONE
    binding.videoProcessingList.visibility = View.VISIBLE

    binding.videoProcessingList.stopScroll()
    binding.videoProcessingList.clearFocus()
    val adapter = (binding.videoProcessingList.adapter as? PlayerChoicePanelAdapter)
        ?: PlayerChoicePanelAdapter(binding).also { binding.videoProcessingList.adapter = it }
    adapter.submit(
        choices = choices,
        selectedValue = selectedValue,
        refreshFontOnChange = refreshFontOnChange,
        onSelected = { value ->
            if (dismissOnSelection) {
                suppressDrawerReopen = suppressDrawerReopenFor(value)
                dismissChoicePanelForSelection(dialog, suppressDrawerReopen) { onSelected(value) }
            } else {
                onSelected(value)
            }
        },
    )
    TvScrollbars.revealAfterLayout(binding.videoProcessingList, binding.videoProcessingScrollbarThumb)

    dialog = AlertDialog.Builder(this).setView(binding.root).create()
    dialog.setOnDismissListener {
        handleChoicePanelDismiss(dialog, restore, suppressDrawerReopen, onDismissReturn)
    }
    binding.videoProcessingDoneBtn.setOnClickListener { dialog.dismiss() }
    if (onDismissReturn != null) {
        overlayChrome.choicePanelReturnActive = true
    }
    showWidePlayerDialog(dialog, VIDEO_PROCESSING_DIALOG_LAYOUT, chrome)
    focusInitialChoiceRow(binding.videoProcessingList, choices, initialFocusValue ?: selectedValue)
}

private fun MPVActivity.dismissChoicePanelForSelection(
    dialog: AlertDialog,
    suppressDrawerReopen: Boolean,
    onSelected: () -> Unit,
) {
    if (suppressDrawerReopen) {
        overlayChrome.trackPanelChildTransition = true
    }
    try {
        dialog.dismiss()
        StackedDialogManager.onDialogDismissed(this, dialog)
        onSelected()
    } finally {
        if (suppressDrawerReopen) {
            overlayChrome.trackPanelChildTransition = false
        }
    }
}

private fun MPVActivity.canReturnFromChoicePanel(): Boolean {
    val activityAlive = !activityIsDestroying && !isFinishing && !isDestroyed
    return activityAlive && !screensaver.active && !playbackSession.playbackEnded
}

private fun MPVActivity.handleChoicePanelDismiss(
    dialog: AlertDialog,
    restore: StateRestoreCallback,
    suppressDrawerReopen: Boolean,
    onDismissReturn: (() -> Unit)?,
) {
    if (!suppressDrawerReopen && onDismissReturn != null) {
        var returnedToParent = false
        try {
            StackedDialogManager.onDialogDismissed(this, dialog)
            if (canReturnFromChoicePanel()) {
                onDismissReturn()
                returnedToParent = true
            }
        } finally {
            overlayChrome.choicePanelReturnActive = false
            restore()
            if (!returnedToParent && !overlayChrome.hasOpenDialog && !screensaver.active) {
                restorePlayerChromeSnapshotIfIdle()
            }
        }
    } else {
        if (onDismissReturn != null) {
            overlayChrome.choicePanelReturnActive = false
        }
        restore()
        if (!suppressDrawerReopen) {
            reopenDrawerIfPending()
        }
    }
}

private fun focusInitialChoiceRow(
    list: RecyclerView,
    choices: List<PlayerPanelChoice>,
    selectedValue: String,
) {
    val selectedIndex = choices.indexOfFirst { it.value == selectedValue }
    val focusPosition = when {
        selectedIndex >= 0 -> selectedIndex
        choices.isNotEmpty() -> 0
        else -> return
    }
    list.scrollToPosition(focusPosition)
    list.post {
        list.findViewHolderForAdapterPosition(focusPosition)?.itemView?.requestFocus()
    }
}

private class PlayerChoicePanelAdapter(
    private val binding: DialogVideoProcessingBinding,
) : RecyclerView.Adapter<PlayerChoicePanelAdapter.ChoiceViewHolder>() {
    private var choices: List<PlayerPanelChoice> = emptyList()
    private var currentSelected: String = ""
    private var refreshFontOnChange: Boolean = false
    private var onSelected: (String) -> Unit = {}

    fun submit(
        choices: List<PlayerPanelChoice>,
        selectedValue: String,
        refreshFontOnChange: Boolean,
        onSelected: (String) -> Unit,
    ) {
        this.choices = choices
        this.currentSelected = selectedValue
        this.refreshFontOnChange = refreshFontOnChange
        this.onSelected = onSelected
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = choices.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChoiceViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return ChoiceViewHolder(DialogSettingOptionItemBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: ChoiceViewHolder, position: Int) {
        holder.bind(choices[position])
    }

    private fun handleChoiceClick(position: Int) {
        val choice = choices.getOrNull(position) ?: return
        val value = choice.value
        val previousIndex = choices.indexOfFirst { it.value == currentSelected }
        currentSelected = value
        if (previousIndex >= 0 && previousIndex != position) notifyItemChanged(previousIndex)
        if (previousIndex != position) notifyItemChanged(position)
        onSelected(value)
        if (refreshFontOnChange) {
            UiFont.applyToViewTree(binding.root)
            binding.videoProcessingList.setItemViewCacheSize(0)
            binding.videoProcessingList.setItemViewCacheSize(VIDEO_PROCESSING_LIST_VIEW_CACHE_SIZE)
            binding.videoProcessingList.recycledViewPool.clear()
        }
    }

    inner class ChoiceViewHolder(
        private val itemBinding: DialogSettingOptionItemBinding,
    ) : RecyclerView.ViewHolder(itemBinding.root) {
        init {
            itemBinding.optionTitleText.maxLines = VIDEO_PROCESSING_ROW_TITLE_LINES
            itemBinding.optionDetailText.maxLines = VIDEO_PROCESSING_ROW_DETAIL_LINES
            itemBinding.root.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) handleChoiceClick(position)
            }
        }

        fun bind(choice: PlayerPanelChoice) {
            val selected = choice.value == currentSelected
            if (itemBinding.root.isActivated != selected) itemBinding.root.isActivated = selected
            itemBinding.optionTitleText.setTextIfChanged(choice.title)
            val hasDetail = choice.detail.isNotBlank()
            itemBinding.optionDetailText.setVisibilityIfChanged(if (hasDetail) View.VISIBLE else View.GONE)
            if (hasDetail) itemBinding.optionDetailText.setTextIfChanged(choice.detail)
            itemBinding.optionCheck.setVisibilityIfChanged(if (selected) View.VISIBLE else View.INVISIBLE)
            if (refreshFontOnChange) {
                UiFont.applyToTextView(itemBinding.optionTitleText)
                if (hasDetail) UiFont.applyToTextView(itemBinding.optionDetailText)
            }
        }
    }
}

private fun String.videoFilterDisplayName(): String {
    return replace('_', ' ').replace('-', ' ').replaceFirstChar { it.uppercase() }
}

@StringRes
private fun String.videoFilterDetailRes(setting: VideoScalerSetting): Int {
    val details = if (setting == VideoScalerSetting.TEMPORAL) {
        TEMPORAL_FILTER_DETAIL_RES
    } else {
        SPATIAL_FILTER_DETAIL_RES
    }
    val fallback = if (setting == VideoScalerSetting.TEMPORAL) {
        R.string.video_filter_temporal_generic_detail
    } else {
        R.string.video_filter_generic_detail
    }
    return details[this] ?: fallback
}

@StringRes
private fun String.interpolationModeDetailRes(): Int = when (this) {
    "display-resample" -> R.string.video_sync_display_resample_detail
    "display-resample-vdrop" -> R.string.video_sync_display_resample_vdrop_detail
    "display-vdrop" -> R.string.video_sync_display_vdrop_detail
    "display-adrop" -> R.string.video_sync_display_adrop_detail
    else -> R.string.video_processing_interpolation_mode_detail
}
