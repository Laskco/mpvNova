package app.mpvnova.player.preferences

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.R
import app.mpvnova.player.UiFont
import app.mpvnova.player.UiScale
import app.mpvnova.player.databinding.ActivitySupportMpvnovaBinding
import com.google.android.material.color.DynamicColors

private const val STATE_SELECTED_INDEX = "support_selected_index"
private const val COMPACT_WIDTH_DP = 680f
private const val GRID_COLUMNS = 2
private const val GRID_GAP_DP = 14f
private const val STACKED_GAP_DP = 14f
private const val SIDE_GAP_DP = 16f
private const val LEFT_WEIGHT = 1.30f
private const val RIGHT_WEIGHT = 0.70f
private const val QR_SIZE_TV_DP = 244f
private const val QR_SIZE_COMPACT_DP = 196f
private const val QR_FADE_START_ALPHA = 0.65f
private const val QR_FADE_MS = 120L

private data class SupportOption(
    @param:StringRes val titleRes: Int,
    @param:StringRes val subtitleRes: Int,
    @param:StringRes val badgeRes: Int?,
    val displayUrl: String,
    val url: String,
    @param:DrawableRes val iconRes: Int,
    @param:DrawableRes val qrRes: Int,
)

private val SUPPORT_OPTIONS = listOf(
    SupportOption(
        titleRes = R.string.support_option_kofi_title,
        subtitleRes = R.string.support_option_kofi_summary,
        badgeRes = R.string.support_badge_zero_fee,
        displayUrl = "ko-fi.com/laskco",
        url = "https://ko-fi.com/laskco",
        iconRes = R.drawable.ic_support_kofi,
        qrRes = R.drawable.qr_support_kofi,
    ),
    SupportOption(
        titleRes = R.string.support_option_bmc_title,
        subtitleRes = R.string.support_option_bmc_summary,
        badgeRes = null,
        displayUrl = "buymeacoffee.com/laskco",
        url = "https://buymeacoffee.com/laskco",
        iconRes = R.drawable.ic_support_bmc,
        qrRes = R.drawable.qr_support_buymeacoffee,
    ),
    SupportOption(
        titleRes = R.string.support_option_paypal_title,
        subtitleRes = R.string.support_option_paypal_summary,
        badgeRes = null,
        displayUrl = "paypal.com/donate",
        url = "https://www.paypal.com/donate/?hosted_button_id=R87TNQANCT8KN",
        iconRes = R.drawable.ic_support_paypal,
        qrRes = R.drawable.qr_support_paypal,
    ),
    SupportOption(
        titleRes = R.string.support_option_torbox_title,
        subtitleRes = R.string.support_option_torbox_summary,
        badgeRes = R.string.support_badge_free,
        displayUrl = "torbox.app (referral)",
        url = "https://torbox.app/subscription?referral=d85753a3-0ae7-4b0d-8501-16781b12cf24",
        iconRes = R.drawable.ic_support_torbox,
        qrRes = R.drawable.qr_support_torbox,
    ),
)

class SupportMpvNovaActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiScale.wrap(newBase))
    }

    private lateinit var binding: ActivitySupportMpvnovaBinding
    private val tiles = mutableListOf<View>()
    private var selectedIndex = -1
    private var showOpenButton = false
    private var isCompactLayout = false

    override fun onCreate(savedInstanceState: Bundle?) {
        AppearanceTheme.applyPreferences(this)
        super.onCreate(savedInstanceState)

        val preferences = PreferenceManager.getDefaultSharedPreferences(this)
        if (preferences.getBoolean("material_you_theming", false)) {
            DynamicColors.applyToActivityIfAvailable(this)
        }
        enableEdgeToEdge()
        binding = ActivitySupportMpvnovaBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        applyWindowInsets()

        showOpenButton = !isTelevisionDevice()
        isCompactLayout = (resources.displayMetrics.widthPixels / resources.displayMetrics.density) < COMPACT_WIDTH_DP

        configureResponsiveLayout()
        populateOptionGrid()
        bindOpenButton()

        val initialIndex = savedInstanceState
            ?.getInt(STATE_SELECTED_INDEX, 0)
            ?.coerceIn(SUPPORT_OPTIONS.indices)
            ?: 0
        selectOption(initialIndex)

        UiFont.applyToViewTree(binding.root)
        tiles.getOrNull(initialIndex)?.let { initialTile ->
            initialTile.post { initialTile.requestFocus() }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (selectedIndex in SUPPORT_OPTIONS.indices) {
            outState.putInt(STATE_SELECTED_INDEX, selectedIndex)
        }
    }

    override fun onDestroy() {
        if (::binding.isInitialized) {
            binding.supportQrImage.animate().cancel()
        }
        super.onDestroy()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        binding.toolbar.post {
            val navButton = (0 until binding.toolbar.childCount)
                .asSequence()
                .map(binding.toolbar::getChildAt)
                .filterIsInstance<ImageButton>()
                .firstOrNull { it.drawable != null }
                ?: return@post
            navButton.id = R.id.settings_back_focus_target
            navButton.isFocusable = true
        }
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.main) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }

    private fun configureResponsiveLayout() {
        binding.supportBody.orientation = if (isCompactLayout) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        binding.supportBody.layoutParams = binding.supportBody.layoutParams.apply {
            height = if (isCompactLayout) {
                LinearLayout.LayoutParams.WRAP_CONTENT
            } else {
                LinearLayout.LayoutParams.MATCH_PARENT
            }
        }

        val leftParams = binding.supportOptionsGrid.layoutParams as LinearLayout.LayoutParams
        val rightParams = binding.supportQrStage.layoutParams as LinearLayout.LayoutParams
        if (isCompactLayout) {
            leftParams.width = LinearLayout.LayoutParams.MATCH_PARENT
            leftParams.height = LinearLayout.LayoutParams.WRAP_CONTENT
            leftParams.weight = 0f
            leftParams.marginEnd = 0
            leftParams.bottomMargin = dpToPx(STACKED_GAP_DP)
            rightParams.width = LinearLayout.LayoutParams.MATCH_PARENT
            rightParams.height = LinearLayout.LayoutParams.WRAP_CONTENT
            rightParams.weight = 0f
        } else {
            leftParams.width = 0
            leftParams.height = LinearLayout.LayoutParams.MATCH_PARENT
            leftParams.weight = LEFT_WEIGHT
            leftParams.marginEnd = dpToPx(SIDE_GAP_DP)
            leftParams.bottomMargin = 0
            rightParams.width = 0
            rightParams.height = LinearLayout.LayoutParams.MATCH_PARENT
            rightParams.weight = RIGHT_WEIGHT
        }
        binding.supportOptionsGrid.layoutParams = leftParams
        binding.supportQrStage.layoutParams = rightParams

        val qrSizePx = dpToPx(if (isCompactLayout) QR_SIZE_COMPACT_DP else QR_SIZE_TV_DP)
        binding.supportQrImage.layoutParams = binding.supportQrImage.layoutParams.apply {
            width = qrSizePx
            height = qrSizePx
        }
    }

    private fun populateOptionGrid() {
        tiles.clear()
        binding.supportOptionsGrid.removeAllViews()
        if (isCompactLayout) {
            populateStackedList()
        } else {
            populateTwoByTwoGrid()
        }
    }

    private fun populateStackedList() {
        val gapPx = dpToPx(STACKED_GAP_DP)
        SUPPORT_OPTIONS.forEachIndexed { index, option ->
            val tile = createOptionTile(option, index)
            tile.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (index > 0) topMargin = gapPx
            }
            tiles.add(tile)
            binding.supportOptionsGrid.addView(tile)
        }
    }

    private fun populateTwoByTwoGrid() {
        val gapPx = dpToPx(GRID_GAP_DP)
        val rows = SUPPORT_OPTIONS.chunked(GRID_COLUMNS)
        rows.forEachIndexed { rowIndex, rowOptions ->
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                ).apply {
                    if (rowIndex > 0) topMargin = gapPx
                }
            }
            rowOptions.forEachIndexed { colIndex, option ->
                val optionIndex = rowIndex * GRID_COLUMNS + colIndex
                val tile = createOptionTile(option, optionIndex)
                tile.layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f,
                ).apply {
                    if (colIndex > 0) marginStart = gapPx
                }
                if (rowIndex == 0) {
                    tile.nextFocusUpId = R.id.settings_back_focus_target
                }
                if (showOpenButton && colIndex == rowOptions.lastIndex) {
                    tile.nextFocusRightId = R.id.supportOpenLinkBtn
                }
                tiles.add(tile)
                rowLayout.addView(tile)
            }
            binding.supportOptionsGrid.addView(rowLayout)
        }
    }

    private fun createOptionTile(option: SupportOption, index: Int): View {
        val tile = layoutInflater.inflate(R.layout.item_support_option_tile, binding.supportOptionsGrid, false)
        tile.id = View.generateViewId()

        tile.findViewById<ImageView>(R.id.supportOptionIcon).setImageResource(option.iconRes)
        tile.findViewById<TextView>(R.id.supportOptionTitle).setText(option.titleRes)
        tile.findViewById<TextView>(R.id.supportOptionSummary).setText(option.subtitleRes)
        tile.findViewById<TextView>(R.id.supportOptionUrl).text = option.displayUrl

        val badge = tile.findViewById<TextView>(R.id.supportOptionBadge)
        if (option.badgeRes != null) {
            badge.isVisible = true
            badge.setText(option.badgeRes)
        } else {
            badge.isVisible = false
        }

        tile.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) selectOption(index)
        }
        tile.setOnClickListener {
            val alreadySelected = selectedIndex == index
            selectOption(index)
            if (alreadySelected) openSupportUrl(option.url)
        }
        return tile
    }

    private fun bindOpenButton() {
        binding.supportOpenLinkBtn.isVisible = showOpenButton
        binding.supportOpenLinkBtn.setOnClickListener {
            val active = SUPPORT_OPTIONS[selectedIndex.coerceIn(SUPPORT_OPTIONS.indices)]
            openSupportUrl(active.url)
        }
        binding.supportOpenLinkBtn.setOnFocusChangeListener { button, hasFocus ->
            if (hasFocus) {
                val activeTile = tiles.getOrNull(selectedIndex.coerceIn(tiles.indices))
                if (activeTile != null) button.nextFocusLeftId = activeTile.id
            }
        }
    }

    private fun selectOption(index: Int) {
        val option = SUPPORT_OPTIONS[index]
        val changed = selectedIndex != index
        val isInitial = selectedIndex < 0
        selectedIndex = index
        tiles.forEachIndexed { idx, tile ->
            tile.isActivated = idx == index
        }
        if (changed) {
            updateQrStage(option, animate = !isInitial)
        }
    }

    private fun updateQrStage(option: SupportOption, animate: Boolean) {
        binding.supportQrTitle.setText(option.titleRes)
        binding.supportQrUrl.text = option.displayUrl

        if (!animate) {
            binding.supportQrImage.setImageResource(option.qrRes)
            binding.supportQrImage.alpha = 1f
            return
        }
        binding.supportQrImage.animate().cancel()
        binding.supportQrImage.alpha = QR_FADE_START_ALPHA
        binding.supportQrImage.setImageResource(option.qrRes)
        binding.supportQrImage.animate()
            .alpha(1f)
            .setDuration(QR_FADE_MS)
            .start()
    }

    private fun isTelevisionDevice(): Boolean {
        val uiModeType = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        return uiModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    private fun dpToPx(dp: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        dp,
        resources.displayMetrics,
    ).toInt()

    private fun openSupportUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.support_no_browser_toast, Toast.LENGTH_SHORT).show()
        }
    }
}
