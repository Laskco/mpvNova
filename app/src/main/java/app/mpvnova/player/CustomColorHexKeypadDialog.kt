@file:Suppress("MagicNumber")

package app.mpvnova.player

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.res.ResourcesCompat
import app.mpvnova.player.preferences.styleAsTvPanel
import kotlin.math.roundToInt

private val HEX_KEYPAD_ROWS = listOf(
    listOf('0', '1', '2', '3'),
    listOf('4', '5', '6', '7'),
    listOf('8', '9', 'A', 'B'),
    listOf('C', 'D', 'E', 'F'),
)

private const val HEX_LENGTH = 6
private const val HEX_DIALOG_WIDTH_FRACTION = 0.44f
private const val HEX_DIALOG_MAX_WIDTH_DP = 460f

internal fun showHexColorKeypadDialog(
    context: Context,
    initialHex: String,
    onColorConfirmed: (Int) -> Unit,
) {
    val controller = HexColorKeypadController(context, initialHex, onColorConfirmed)
    val dialog = AlertDialog.Builder(context)
        .setView(controller.rootView)
        .create()
    controller.bindDialog(dialog)
    dialog.show()
    dialog.styleAsTvPanel(applyDepth = true)
    controller.attachKeyListener(dialog)
    dialog.window?.apply {
        val metrics = context.resources.displayMetrics
        val maxWidthPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            HEX_DIALOG_MAX_WIDTH_DP,
            metrics,
        ).toInt()
        setLayout(
            minOf((metrics.widthPixels * HEX_DIALOG_WIDTH_FRACTION).toInt(), maxWidthPx),
            WindowManager.LayoutParams.WRAP_CONTENT,
        )
    }
    controller.requestInitialFocus()
}

private class HexColorKeypadController(
    private val context: Context,
    initialHex: String,
    private val onColorConfirmed: (Int) -> Unit,
) {
    private var hexInput: String = initialHex
        .trim()
        .removePrefix("#")
        .uppercase()
        .filter { it in '0'..'9' || it in 'A'..'F' }
        .take(HEX_LENGTH)

    private lateinit var previewSwatch: View
    private lateinit var hexDisplayText: TextView
    private lateinit var firstKeyButton: Button
    private lateinit var deleteButton: Button
    private lateinit var clearButton: Button
    private lateinit var cancelButton: Button
    private lateinit var applyButton: Button

    val rootView: LinearLayout = buildRootView()

    fun bindDialog(dialog: AlertDialog) {
        deleteButton.setOnClickListener {
            if (hexInput.isNotEmpty()) {
                hexInput = hexInput.dropLast(1)
                refreshDisplay()
            }
        }
        clearButton.setOnClickListener {
            hexInput = ""
            refreshDisplay()
        }
        cancelButton.setOnClickListener { dialog.dismiss() }
        applyButton.setOnClickListener {
            val parsed = parseCustomHexColor(hexInput) ?: return@setOnClickListener
            dialog.dismiss()
            StackedDialogManager.onDialogDismissed(context, dialog)
            onColorConfirmed(parsed)
        }
    }

    fun attachKeyListener(dialog: AlertDialog) {
        val host = StackedDialogManager.findHostActivity(context) as? MPVActivity
        dialog.setOnKeyListener { _, keyCode, event ->
            host?.noteScreensaverActivity()
            handleHardwareHexKey(keyCode, event)
        }
    }

    fun requestInitialFocus() {
        firstKeyButton.post { firstKeyButton.requestFocus() }
    }

    private fun handleHardwareHexKey(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            if (hexInput.isNotEmpty()) {
                hexInput = hexInput.dropLast(1)
                refreshDisplay()
            }
            return true
        }
        val ch = event.unicodeChar.takeIf { it != 0 }?.toChar()?.uppercaseChar() ?: return false
        if (ch in '0'..'9' || ch in 'A'..'F') {
            appendDigit(ch)
            return true
        }
        return false
    }

    private fun appendDigit(digit: Char) {
        if (hexInput.length >= HEX_LENGTH) return
        hexInput += digit
        refreshDisplay()
        if (hexInput.length == HEX_LENGTH) {
            applyButton.requestFocus()
        }
    }

    private fun buildRootView(): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = AppearanceTheme.createDialogShellDrawable(context)
            setPadding(dp(22), dp(18), dp(22), dp(18))
        }
        root.addView(TextView(context).apply {
            setText(R.string.custom_color_hex_title)
            setTextColor(context.getColor(R.color.tv_text))
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(context).apply {
            setText(R.string.custom_color_hex_subtitle)
            setTextColor(context.getColor(R.color.tv_text_dim))
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(3) }
        })
        root.addView(buildPreviewBar())
        root.addView(buildKeypadGrid())
        root.addView(buildEditRow())
        root.addView(buildConfirmRow())
        UiFont.applyToViewTree(root)
        AppearanceTheme.applyTextPaletteToViewTree(root)
        refreshDisplay()
        return root
    }

    private fun buildPreviewBar(): LinearLayout {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
            background = themedDrawable(R.drawable.bg_tv_panel_card)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        previewSwatch = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                marginEnd = dp(12)
            }
        }
        hexDisplayText = TextView(context).apply {
            setTextColor(context.getColor(R.color.tv_text))
            textSize = 20f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        bar.addView(previewSwatch)
        bar.addView(hexDisplayText)
        return bar
    }

    private fun buildKeypadGrid(): LinearLayout {
        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        }
        HEX_KEYPAD_ROWS.forEachIndexed { rowIndex, chars ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (rowIndex > 0) topMargin = dp(6)
                }
            }
            chars.forEachIndexed { colIndex, ch ->
                val btn = Button(context).apply {
                    text = ch.toString()
                    isAllCaps = false
                    textSize = 15f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(context.getColor(R.color.tv_text))
                    background = themedDrawable(R.drawable.bg_player_title_style_action)
                    layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                        if (colIndex > 0) marginStart = dp(6)
                    }
                    setOnClickListener { appendDigit(ch) }
                }
                if (rowIndex == 0 && colIndex == 0) {
                    firstKeyButton = btn
                }
                row.addView(btn)
            }
            grid.addView(row)
        }
        return grid
    }

    private fun buildEditRow(): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        deleteButton = createActionButton(context.getString(R.string.custom_color_hex_delete))
        clearButton = createActionButton(context.getString(R.string.custom_color_hex_clear)).apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
        }
        row.addView(deleteButton)
        row.addView(clearButton)
        return row
    }

    private fun buildConfirmRow(): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        cancelButton = createActionButton(context.getString(R.string.dialog_cancel))
        applyButton = createActionButton(context.getString(R.string.custom_color_apply)).apply {
            isActivated = true
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
        }
        row.addView(cancelButton)
        row.addView(applyButton)
        return row
    }

    private fun createActionButton(label: String): Button = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = 12.5f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(context.getColor(R.color.tv_text))
        background = themedDrawable(R.drawable.bg_player_title_style_action)
        layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
    }

    private fun refreshDisplay() {
        val padded = hexInput.padEnd(HEX_LENGTH, '_')
        hexDisplayText.text = "#$padded"
        val parsed = parseCustomHexColor(hexInput)
        val previewColor = parsed ?: Color.argb(60, 128, 128, 128)
        previewSwatch.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(previewColor)
            setStroke(dp(1).coerceAtLeast(1), Color.argb(140, 255, 255, 255))
        }
        val valid = parsed != null
        applyButton.isEnabled = valid
        applyButton.alpha = if (valid) 1f else 0.45f
    }

    private fun themedDrawable(resId: Int) =
        ResourcesCompat.getDrawable(context.resources, resId, context.theme)

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()
}
