package app.mpvnova.player

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, Error Correction Level M, Versions 1..6).
 * Supports payloads up to 106 UTF-8 bytes, ideal for LAN URLs and short pairing links.
 */
internal object QrCodeEncoder {
    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val dataCodewords: Int,
        val ecPerBlock: Int,
        val blockCount: Int,
        val alignCenter: Int,
    )

    private val VERSIONS = arrayOf(
        VersionSpec(version = 1, size = 21, dataCodewords = 16, ecPerBlock = 10, blockCount = 1, alignCenter = 0),
        VersionSpec(version = 2, size = 25, dataCodewords = 28, ecPerBlock = 16, blockCount = 1, alignCenter = 18),
        VersionSpec(version = 3, size = 29, dataCodewords = 44, ecPerBlock = 26, blockCount = 1, alignCenter = 22),
        VersionSpec(version = 4, size = 33, dataCodewords = 64, ecPerBlock = 18, blockCount = 2, alignCenter = 26),
        VersionSpec(version = 5, size = 37, dataCodewords = 86, ecPerBlock = 24, blockCount = 2, alignCenter = 30),
        VersionSpec(version = 6, size = 41, dataCodewords = 108, ecPerBlock = 16, blockCount = 4, alignCenter = 34),
    )

    private const val MODE_BYTE = 0x04
    private const val BYTE_MASK = 0xFF
    private const val BIT_MSB = 7
    private const val PAD_BYTE_A = 0xEC
    private const val PAD_BYTE_B = 0x11
    private const val GF_POLY = 0x11D
    private const val FORMAT_ECC_M = 0x00
    private const val FORMAT_MASK = 0x5412
    private const val FORMAT_POLY = 0x537
    private const val FORMAT_BCH_STEPS = 10
    private const val FORMAT_BCH_SHIFT = 9
    private const val FORMAT_BIT_COUNT = 15
    private const val FORMAT_MAX_BIT = 14
    private const val FORMAT_BIT_SIX = 6
    private const val FORMAT_BIT_SEVEN = 7
    private const val FORMAT_BIT_EIGHT = 8
    private const val FINDER_SIZE = 7
    private const val FINDER_CENTER = 3
    private const val FINDER_EDGE = 4
    private const val FINDER_OUTER_RING = 4
    private const val QUIET_ZONE = 4
    private const val MASK_COUNT = 8
    private const val MASK_CASE_THREE = 3
    private const val MASK_CASE_FOUR = 4
    private const val MASK_CASE_FIVE = 5
    private const val MASK_CASE_SIX = 6
    private const val MASK_MOD_THREE = 3
    private const val BITS_PER_BYTE = 8
    private const val NIBBLE_BITS = 4
    private const val DARK_MODULE_OFFSET = 8
    private const val ALIGN_RADIUS = 2
    private const val TIMING_LINE = 6
    private const val PENALTY_RUN_BASE = 3
    private const val PENALTY_RUN_MIN = 5
    private const val PENALTY_BLOCK = 3
    private const val PENALTY_FINDER = 40
    private const val PENALTY_BALANCE_STEP = 5
    private const val PENALTY_BALANCE_WEIGHT = 10
    private const val PERCENT_SCALE = 100
    private const val PERCENT_HALF = 50
    private const val FINDER_PATTERN_A = 0b10111010000
    private const val FINDER_PATTERN_B = 0b00001011101
    private const val FINDER_WINDOW_MASK = 0x7FF
    private const val FINDER_WINDOW_MIN = 10

    fun renderBitmap(content: String, pixelSize: Int): Bitmap? {
        val matrix = encode(content) ?: return null
        val modules = matrix.size
        val totalModules = modules + QUIET_ZONE * 2
        val scale = (pixelSize / totalModules).coerceAtLeast(1)
        val dim = totalModules * scale
        val pixels = IntArray(dim * dim) { Color.WHITE }
        for (y in 0 until modules) {
            val row = matrix[y]
            for (x in 0 until modules) {
                if (!row[x]) continue
                val startY = (y + QUIET_ZONE) * scale
                val startX = (x + QUIET_ZONE) * scale
                for (dy in 0 until scale) {
                    val rowOffset = (startY + dy) * dim + startX
                    for (dx in 0 until scale) {
                        pixels[rowOffset + dx] = Color.BLACK
                    }
                }
            }
        }
        return Bitmap.createBitmap(pixels, dim, dim, Bitmap.Config.ARGB_8888)
    }

    internal fun encode(content: String): Array<BooleanArray>? {
        val bytes = content.toByteArray(Charsets.UTF_8)
        val spec = VERSIONS.firstOrNull { bytes.size <= it.dataCodewords - 2 } ?: return null
        val codewords = buildFinalCodewords(bytes, spec)
        val isFunction = Array(spec.size) { BooleanArray(spec.size) }
        val base = Array(spec.size) { BooleanArray(spec.size) }
        drawFunctionPatterns(base, isFunction, spec)
        placeDataBits(base, isFunction, codewords)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestMatrix = base
        for (mask in 0 until MASK_COUNT) {
            val candidate = copyMatrix(base)
            applyMask(candidate, isFunction, mask)
            drawFormatBits(candidate, mask)
            val penalty = computePenalty(candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestMatrix = candidate
            }
        }
        drawFormatBits(bestMatrix, bestMask)
        return bestMatrix
    }

    private fun buildFinalCodewords(payload: ByteArray, spec: VersionSpec): ByteArray {
        val data = ByteArray(spec.dataCodewords)
        var bitPos = 0
        fun appendBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                if (((value ushr i) and 1) != 0) {
                    val shift = BIT_MSB - (bitPos % BITS_PER_BYTE)
                    data[bitPos / BITS_PER_BYTE] =
                        (data[bitPos / BITS_PER_BYTE].toInt() or (1 shl shift)).toByte()
                }
                bitPos++
            }
        }
        appendBits(MODE_BYTE, NIBBLE_BITS)
        appendBits(payload.size, BITS_PER_BYTE)
        for (b in payload) {
            appendBits(b.toInt() and BYTE_MASK, BITS_PER_BYTE)
        }
        val totalDataBits = spec.dataCodewords * BITS_PER_BYTE
        val terminatorBits = (totalDataBits - bitPos).coerceAtMost(NIBBLE_BITS)
        bitPos += terminatorBits
        val alignBits = (BITS_PER_BYTE - (bitPos % BITS_PER_BYTE)) % BITS_PER_BYTE
        bitPos += alignBits
        var padIndex = bitPos / BITS_PER_BYTE
        var toggle = false
        while (padIndex < spec.dataCodewords) {
            data[padIndex++] = (if (toggle) PAD_BYTE_B else PAD_BYTE_A).toByte()
            toggle = !toggle
        }
        return interleaveWithEcc(data, spec)
    }

    private fun interleaveWithEcc(data: ByteArray, spec: VersionSpec): ByteArray {
        val blockDataLen = spec.dataCodewords / spec.blockCount
        val divisor = reedSolomonDivisor(spec.ecPerBlock)
        val dataBlocks = Array(spec.blockCount) { idx ->
            data.copyOfRange(idx * blockDataLen, (idx + 1) * blockDataLen)
        }
        val eccBlocks = Array(spec.blockCount) { idx ->
            reedSolomonRemainder(dataBlocks[idx], divisor)
        }
        val out = ByteArray(spec.dataCodewords + spec.ecPerBlock * spec.blockCount)
        var pos = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until spec.blockCount) {
                out[pos++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (b in 0 until spec.blockCount) {
                out[pos++] = eccBlocks[b][i]
            }
        }
        return out
    }

    private fun reedSolomonDivisor(degree: Int): ByteArray {
        val result = ByteArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                val next = if (j + 1 < degree) result[j + 1].toInt() and BYTE_MASK else 0
                result[j] = (gfMultiply(result[j].toInt() and BYTE_MASK, root) xor next).toByte()
            }
            root = gfMultiply(root, 2)
        }
        return result
    }

    private fun reedSolomonRemainder(data: ByteArray, divisor: ByteArray): ByteArray {
        val rem = ByteArray(divisor.size)
        for (byte in data) {
            val factor = (byte.toInt() and BYTE_MASK) xor (rem[0].toInt() and BYTE_MASK)
            System.arraycopy(rem, 1, rem, 0, rem.size - 1)
            rem[rem.size - 1] = 0
            for (i in divisor.indices) {
                val cur = rem[i].toInt() and BYTE_MASK
                val div = divisor[i].toInt() and BYTE_MASK
                rem[i] = (cur xor gfMultiply(div, factor)).toByte()
            }
        }
        return rem
    }

    private fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in BIT_MSB downTo 0) {
            z = (z shl 1) xor ((z ushr BIT_MSB) * GF_POLY)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    private fun drawFunctionPatterns(
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>,
        spec: VersionSpec,
    ) {
        val size = spec.size
        for (i in 0 until size) {
            setFunction(modules, isFunction, TIMING_LINE, i, i % 2 == 0)
            setFunction(modules, isFunction, i, TIMING_LINE, i % 2 == 0)
        }
        drawFinder(modules, isFunction, FINDER_CENTER, FINDER_CENTER)
        drawFinder(modules, isFunction, size - FINDER_EDGE, FINDER_CENTER)
        drawFinder(modules, isFunction, FINDER_CENTER, size - FINDER_EDGE)
        if (spec.alignCenter > 0) {
            drawAlignment(modules, isFunction, spec.alignCenter, spec.alignCenter)
        }
        reserveFormatAreas(modules, isFunction, size)
    }

    private fun drawFinder(
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>,
        cx: Int,
        cy: Int,
    ) {
        val size = modules.size
        for (dy in -FINDER_OUTER_RING..FINDER_OUTER_RING) {
            for (dx in -FINDER_OUTER_RING..FINDER_OUTER_RING) {
                val x = cx + dx
                val y = cy + dy
                if (x in 0 until size && y in 0 until size) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunction(modules, isFunction, x, y, dist != 2 && dist != FINDER_OUTER_RING)
                }
            }
        }
    }

    private fun drawAlignment(
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>,
        cx: Int,
        cy: Int,
    ) {
        for (dy in -ALIGN_RADIUS..ALIGN_RADIUS) {
            for (dx in -ALIGN_RADIUS..ALIGN_RADIUS) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                setFunction(modules, isFunction, cx + dx, cy + dy, dist != 1)
            }
        }
    }

    private fun reserveFormatAreas(
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>,
        size: Int,
    ) {
        for (i in 0..DARK_MODULE_OFFSET) {
            if (i != TIMING_LINE) {
                setFunction(modules, isFunction, DARK_MODULE_OFFSET, i, false)
                setFunction(modules, isFunction, i, DARK_MODULE_OFFSET, false)
            }
        }
        for (i in 0 until FINDER_SIZE) {
            setFunction(modules, isFunction, DARK_MODULE_OFFSET, size - 1 - i, false)
        }
        for (i in 0 until DARK_MODULE_OFFSET) {
            setFunction(modules, isFunction, size - 1 - i, DARK_MODULE_OFFSET, false)
        }
        setFunction(modules, isFunction, DARK_MODULE_OFFSET, size - DARK_MODULE_OFFSET, true)
    }

    private fun placeDataBits(
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>,
        codewords: ByteArray,
    ) {
        val size = modules.size
        val totalBits = codewords.size * BITS_PER_BYTE
        var bitIdx = 0
        var right = size - 1
        while (right >= 1) {
            if (right == TIMING_LINE) right--
            val upward = ((right + 1) and 2) == 0
            for (vert in 0 until size) {
                val y = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val x = right - j
                    if (!isFunction[y][x]) {
                        val dark = bitIdx < totalBits &&
                            (((codewords[bitIdx ushr 3].toInt() ushr (7 - (bitIdx and 7))) and 1) != 0)
                        modules[y][x] = dark
                        bitIdx++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>,
        mask: Int,
    ) {
        val size = modules.size
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (!isFunction[y][x] && shouldInvert(x, y, mask)) {
                    modules[y][x] = !modules[y][x]
                }
            }
        }
    }

    private fun shouldInvert(x: Int, y: Int, mask: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % MASK_MOD_THREE == 0
        MASK_CASE_THREE -> (x + y) % MASK_MOD_THREE == 0
        MASK_CASE_FOUR -> (x / MASK_MOD_THREE + y / 2) % 2 == 0
        MASK_CASE_FIVE -> (x * y) % 2 + (x * y) % MASK_MOD_THREE == 0
        MASK_CASE_SIX -> ((x * y) % 2 + (x * y) % MASK_MOD_THREE) % 2 == 0
        else -> ((x + y) % 2 + (x * y) % MASK_MOD_THREE) % 2 == 0
    }

    private fun drawFormatBits(modules: Array<BooleanArray>, mask: Int) {
        val data = (FORMAT_ECC_M shl MASK_MOD_THREE) or mask
        var rem = data
        repeat(FORMAT_BCH_STEPS) {
            rem = (rem shl 1) xor ((rem ushr FORMAT_BCH_SHIFT) * FORMAT_POLY)
        }
        val bits = ((data shl FORMAT_BCH_STEPS) or rem) xor FORMAT_MASK
        val size = modules.size
        for (i in 0..5) {
            modules[i][DARK_MODULE_OFFSET] = ((bits ushr i) and 1) != 0
        }
        modules[FORMAT_BIT_SEVEN][DARK_MODULE_OFFSET] = ((bits ushr FORMAT_BIT_SIX) and 1) != 0
        modules[DARK_MODULE_OFFSET][DARK_MODULE_OFFSET] = ((bits ushr FORMAT_BIT_SEVEN) and 1) != 0
        modules[DARK_MODULE_OFFSET][FORMAT_BIT_SEVEN] = ((bits ushr FORMAT_BIT_EIGHT) and 1) != 0
        for (i in 9..FORMAT_MAX_BIT) {
            modules[DARK_MODULE_OFFSET][FORMAT_MAX_BIT - i] = ((bits ushr i) and 1) != 0
        }
        for (i in 0..FORMAT_BIT_SEVEN) {
            modules[DARK_MODULE_OFFSET][size - 1 - i] = ((bits ushr i) and 1) != 0
        }
        for (i in FORMAT_BIT_EIGHT..FORMAT_MAX_BIT) {
            modules[size - FORMAT_BIT_COUNT + i][DARK_MODULE_OFFSET] = ((bits ushr i) and 1) != 0
        }
        modules[size - DARK_MODULE_OFFSET][DARK_MODULE_OFFSET] = true
    }

    private fun computePenalty(modules: Array<BooleanArray>): Int {
        val size = modules.size
        var penalty = linePenalty(modules, size, horizontal = true) +
            linePenalty(modules, size, horizontal = false)
        var darkCount = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (modules[y][x]) darkCount++
                if (y + 1 < size && x + 1 < size) {
                    val color = modules[y][x]
                    if (color == modules[y][x + 1] &&
                        color == modules[y + 1][x] &&
                        color == modules[y + 1][x + 1]
                    ) {
                        penalty += PENALTY_BLOCK
                    }
                }
            }
        }
        val total = size * size
        val percent = (darkCount * PERCENT_SCALE) / total
        val deviation = kotlin.math.abs(percent - PERCENT_HALF) / PENALTY_BALANCE_STEP
        return penalty + deviation * PENALTY_BALANCE_WEIGHT
    }

    private fun linePenalty(modules: Array<BooleanArray>, size: Int, horizontal: Boolean): Int {
        var score = 0
        for (outer in 0 until size) {
            var runColor = false
            var runLen = 0
            var pattern = 0
            for (inner in 0 until size) {
                val dark = if (horizontal) modules[outer][inner] else modules[inner][outer]
                if (inner == 0 || dark != runColor) {
                    if (runLen >= PENALTY_RUN_MIN) score += PENALTY_RUN_BASE + (runLen - PENALTY_RUN_MIN)
                    runColor = dark
                    runLen = 1
                } else {
                    runLen++
                }
                pattern = ((pattern shl 1) or if (dark) 1 else 0) and FINDER_WINDOW_MASK
                if (inner >= FINDER_WINDOW_MIN &&
                    (pattern == FINDER_PATTERN_A || pattern == FINDER_PATTERN_B)
                ) {
                    score += PENALTY_FINDER
                }
            }
            if (runLen >= PENALTY_RUN_MIN) score += PENALTY_RUN_BASE + (runLen - PENALTY_RUN_MIN)
        }
        return score
    }

    private fun setFunction(
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>,
        x: Int,
        y: Int,
        dark: Boolean,
    ) {
        modules[y][x] = dark
        isFunction[y][x] = true
    }

    private fun copyMatrix(src: Array<BooleanArray>): Array<BooleanArray> =
        Array(src.size) { y -> src[y].copyOf() }
}
