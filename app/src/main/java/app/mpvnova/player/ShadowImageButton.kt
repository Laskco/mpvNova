package app.mpvnova.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableContainer
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.util.AttributeSet
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.graphics.drawable.DrawableCompat
import kotlin.math.roundToInt

private class OutlinedIconPainter(private val view: ImageView) {
    private val outlineOffsetPx = (view.resources.displayMetrics.density * OUTLINE_OFFSET_DP)
        .roundToInt()
        .coerceAtLeast(1)
        .toFloat()
    private val shadowOffsetPx = (view.resources.displayMetrics.density * SHADOW_OFFSET_DP)
        .roundToInt()
        .coerceAtLeast(1)
        .toFloat()
    private class SilhouetteSlot {
        var source: Drawable? = null
        var silhouette: Drawable? = null
        var bakedBitmap: Bitmap? = null
        var cachedWidth = 0
        var cachedHeight = 0
        var cachedPaddingLeft = 0
        var cachedPaddingTop = 0
        var cachedPaddingRight = 0
        var cachedPaddingBottom = 0
        var cachedLevel = -1
        var cachedStateHash = 0
        var cachedMatrixHash = 0
        var cachedConstantState: Drawable.ConstantState? = null
        val cachedBounds = Rect()

        fun clear() {
            bakedBitmap = null
            source = null
            silhouette = null
            cachedConstantState = null
            cachedWidth = 0
            cachedHeight = 0
        }
    }

    private val slots = Array(CACHE_SLOT_COUNT) { SilhouetteSlot() }
    private var nextEvictSlot = 0
    private val bakedCanvas = Canvas()
    private val bakedPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val matrixValues = FloatArray(MATRIX_VALUE_COUNT)

    fun draw(canvas: Canvas) {
        val icon = view.drawable ?: return
        val iconAlpha = icon.alpha
        if (iconAlpha <= 0) return
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0) return

        val bitmap = ensureBakedSilhouette(icon, width, height) ?: return
        bakedPaint.alpha = iconAlpha
        canvas.drawBitmap(bitmap, 0f, 0f, bakedPaint)
    }

    fun recycle() {
        bakedCanvas.setBitmap(null)
        slots.forEach { it.clear() }
        nextEvictSlot = 0
    }

    private fun ensureBakedSilhouette(
        icon: Drawable,
        width: Int,
        height: Int,
    ): Bitmap? {
        val iconBounds = icon.bounds
        val iconLevel = icon.level
        val tracksState = icon.tracksGeometricState()
        val iconState = if (tracksState) icon.state else null
        val iconStateHash = iconState?.contentHashCode() ?: 0
        view.imageMatrix.getValues(matrixValues)
        val matrixHash = matrixValues.contentHashCode()
        val constantState = icon.constantState

        for (slot in slots) {
            val valid = isSlotValid(
                slot,
                icon,
                constantState,
                width,
                height,
                iconBounds,
                iconLevel,
                iconStateHash,
                matrixHash,
            )
            if (valid) return slot.bakedBitmap
        }
        val slot = selectSlotFor(icon, constantState)
        val decoration = silhouetteFor(slot, icon, constantState) ?: return null
        if (decoration.bounds != iconBounds) decoration.bounds = iconBounds
        if (decoration.level != iconLevel) decoration.level = iconLevel
        if (iconState != null && !decoration.state.contentEquals(iconState)) decoration.state = iconState

        val bitmap = obtainBitmap(slot, width, height)
        bitmap.eraseColor(Color.TRANSPARENT)
        bakedCanvas.setBitmap(bitmap)
        drawSilhouettePasses(bakedCanvas, decoration, width, height)

        slot.cachedWidth = width
        slot.cachedHeight = height
        slot.cachedPaddingLeft = view.paddingLeft
        slot.cachedPaddingTop = view.paddingTop
        slot.cachedPaddingRight = view.paddingRight
        slot.cachedPaddingBottom = view.paddingBottom
        slot.cachedBounds.set(iconBounds)
        slot.cachedLevel = iconLevel
        slot.cachedStateHash = iconStateHash
        slot.cachedMatrixHash = matrixHash
        return bitmap
    }

    private fun selectSlotFor(icon: Drawable, constantState: Drawable.ConstantState?): SilhouetteSlot {
        slots.firstOrNull { it.source === icon && it.cachedConstantState == constantState }?.let { return it }
        slots.firstOrNull { it.source == null }?.let { return it }
        val chosen = slots[nextEvictSlot]
        nextEvictSlot = (nextEvictSlot + 1) % slots.size
        return chosen
    }

    @Suppress("LongParameterList")
    private fun isSlotValid(
        slot: SilhouetteSlot,
        icon: Drawable,
        constantState: Drawable.ConstantState?,
        width: Int,
        height: Int,
        iconBounds: Rect,
        iconLevel: Int,
        iconStateHash: Int,
        matrixHash: Int,
    ): Boolean {
        val current = slot.bakedBitmap
        val samePadding = slot.cachedPaddingLeft == view.paddingLeft &&
            slot.cachedPaddingTop == view.paddingTop &&
            slot.cachedPaddingRight == view.paddingRight &&
            slot.cachedPaddingBottom == view.paddingBottom
        return current != null &&
            !current.isRecycled &&
            slot.source === icon &&
            slot.cachedConstantState == constantState &&
            slot.cachedWidth == width &&
            slot.cachedHeight == height &&
            samePadding &&
            slot.cachedBounds == iconBounds &&
            slot.cachedLevel == iconLevel &&
            slot.cachedStateHash == iconStateHash &&
            slot.cachedMatrixHash == matrixHash
    }

    private fun drawSilhouettePasses(
        canvas: Canvas,
        decoration: Drawable,
        width: Int,
        height: Int,
    ) {
        decoration.alpha = (FULL_ALPHA * OUTLINE_ALPHA).toInt()
        drawAt(canvas, decoration, -outlineOffsetPx, 0f, width, height)
        drawAt(canvas, decoration, outlineOffsetPx, 0f, width, height)
        drawAt(canvas, decoration, 0f, -outlineOffsetPx, width, height)
        drawAt(canvas, decoration, 0f, outlineOffsetPx, width, height)

        decoration.alpha = (FULL_ALPHA * SHADOW_ALPHA).toInt()
        drawAt(canvas, decoration, 0f, shadowOffsetPx, width, height)
    }

    private fun obtainBitmap(slot: SilhouetteSlot, width: Int, height: Int): Bitmap {
        val current = slot.bakedBitmap
        if (current != null && !current.isRecycled && current.width == width && current.height == height) {
            return current
        }
        bakedCanvas.setBitmap(null)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            slot.bakedBitmap = it
        }
    }

    private fun drawAt(
        canvas: Canvas,
        decoration: Drawable,
        offsetX: Float,
        offsetY: Float,
        width: Int,
        height: Int,
    ) {
        val saveCount = canvas.save()
        if (view.cropToPadding) {
            canvas.clipRect(
                view.paddingLeft,
                view.paddingTop,
                width - view.paddingRight,
                height - view.paddingBottom,
            )
        }
        canvas.translate(
            view.paddingLeft.toFloat() + offsetX,
            view.paddingTop.toFloat() + offsetY,
        )
        canvas.concat(view.imageMatrix)
        decoration.draw(canvas)
        canvas.restoreToCount(saveCount)
    }

    private fun silhouetteFor(
        slot: SilhouetteSlot,
        icon: Drawable,
        constantState: Drawable.ConstantState?,
    ): Drawable? {
        if (slot.source !== icon || slot.cachedConstantState != constantState) {
            slot.source = icon
            slot.cachedConstantState = constantState
            slot.silhouette = constantState
                ?.newDrawable(view.resources)
                ?.mutate()
                ?.also { DrawableCompat.setTint(it, Color.BLACK) }
        }
        return slot.silhouette
    }

    private companion object {
        const val CACHE_SLOT_COUNT = 4
        const val FULL_ALPHA = 255
        const val MATRIX_VALUE_COUNT = 9
        const val OUTLINE_ALPHA = 0.52f
        const val SHADOW_ALPHA = 0.48f
        const val OUTLINE_OFFSET_DP = 0.55f
        const val SHADOW_OFFSET_DP = 1.1f
    }
}

private fun Drawable.tracksGeometricState(): Boolean = when (this) {
    is DrawableContainer -> true
    is DrawableWrapper -> drawable?.tracksGeometricState() == true
    is LayerDrawable -> (0 until numberOfLayers).any { getDrawable(it)?.tracksGeometricState() == true }
    else -> false
}

/** Draws a cached icon silhouette without per-frame allocations. */
open class ShadowImageButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.imageButtonStyle,
) : AppCompatImageButton(context, attrs, defStyleAttr) {
    private val iconPainter = OutlinedIconPainter(this)

    var outlineAndShadowEnabled: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (isShown) invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        if (outlineAndShadowEnabled) iconPainter.draw(canvas)
        super.onDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        iconPainter.recycle()
        super.onDetachedFromWindow()
    }
}
