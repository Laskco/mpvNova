package app.mpvnova.player.preferences

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import androidx.annotation.ColorInt
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.R
import kotlin.math.roundToInt

private data class MarkdownThemePalette(
    @param:ColorInt val primaryColor: Int,
    @param:ColorInt val accentColor: Int,
    @param:ColorInt val mutedColor: Int,
    val bulletIndentPx: Int,
    val bulletHangingPx: Int,
    val nestedIndentPx: Int,
    val nestedHangingPx: Int,
    val quoteIndentPx: Int,
)

private val HEADING_LINE_REGEX = Regex("""^(#{1,4})\s+(.+?)\s*#*$""")
private val BULLET_LINE_REGEX = Regex("""^(\s*)[*\-+]\s+(.*)$""")
private val ORDERED_LINE_REGEX = Regex("""^(\s*)(\d+)\.\s+(.*)$""")
private val HORIZONTAL_RULE_REGEX = Regex("""^\s*([-*_])\s*\1\s*\1[\s\-*_]*$""")
private val CODE_FENCE_REGEX = Regex("""^\s*```.*$""")
private val HTML_BREAK_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val INLINE_TOKEN_REGEX = Regex(
    """`([^`\n]+)`|\[([^\]]+)]\(([^)\s]+)\)|\*\*([^*]+)\*\*|""" +
        """__([^_]+)__|~~([^~]+)~~|\*([^*\n]+)\*|(?<![\w])_([^_\n]+)_(?![\w])""",
)

private const val HEADING_H1_SCALE = 1.18f
private const val HEADING_H2_SCALE = 1.10f
private const val HEADING_H3_SCALE = 1.04f
private const val INLINE_CODE_SCALE = 0.94f
private const val BULLET_INDENT_DP = 4f
private const val BULLET_HANGING_DP = 16f
private const val NESTED_INDENT_DP = 18f
private const val NESTED_HANGING_DP = 30f
private const val QUOTE_INDENT_DP = 14f
private const val NESTED_SPACES_THRESHOLD = 2

internal data class ReleaseMarkdownColors(
    @param:ColorInt val primaryColor: Int,
    @param:ColorInt val accentColor: Int,
    @param:ColorInt val mutedColor: Int,
    val density: Float,
) {
    companion object {
        fun fromContext(context: Context): ReleaseMarkdownColors = ReleaseMarkdownColors(
            primaryColor = AppearanceTheme.resolveColorRes(context, R.attr.mpvTextPrimary, R.color.tv_text),
            accentColor = AppearanceTheme.resolveColorRes(context, R.attr.mpvAccentHot, R.color.tv_purple_hot),
            mutedColor = AppearanceTheme.resolveColorRes(context, R.attr.mpvTextMute, R.color.tv_text_mute),
            density = context.resources.displayMetrics.density,
        )
    }
}

internal fun renderReleaseMarkdown(context: Context, rawMarkdown: String): CharSequence =
    renderReleaseMarkdown(ReleaseMarkdownColors.fromContext(context), rawMarkdown)

internal fun renderReleaseMarkdown(colors: ReleaseMarkdownColors, rawMarkdown: String): CharSequence {
    val normalized = rawMarkdown
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(HTML_BREAK_REGEX, "\n")
        .trim()
    if (normalized.isEmpty()) return ""

    val density = colors.density
    val palette = MarkdownThemePalette(
        primaryColor = colors.primaryColor,
        accentColor = colors.accentColor,
        mutedColor = colors.mutedColor,
        bulletIndentPx = (BULLET_INDENT_DP * density).roundToInt(),
        bulletHangingPx = (BULLET_HANGING_DP * density).roundToInt(),
        nestedIndentPx = (NESTED_INDENT_DP * density).roundToInt(),
        nestedHangingPx = (NESTED_HANGING_DP * density).roundToInt(),
        quoteIndentPx = (QUOTE_INDENT_DP * density).roundToInt(),
    )

    val builder = SpannableStringBuilder()
    var inCodeBlock = false
    var pendingBlankLine = false

    for (rawLine in normalized.lines()) {
        val headingMatch = if (!inCodeBlock && rawLine.isNotBlank()) {
            HEADING_LINE_REGEX.matchEntire(rawLine.trim())
        } else {
            null
        }
        when {
            CODE_FENCE_REGEX.matches(rawLine) -> inCodeBlock = !inCodeBlock
            inCodeBlock -> {
                appendSeparator(builder, extraBlank = pendingBlankLine)
                pendingBlankLine = false
                appendCodeLine(builder, rawLine, palette)
            }
            rawLine.isBlank() || HORIZONTAL_RULE_REGEX.matches(rawLine) -> {
                if (builder.isNotEmpty()) pendingBlankLine = true
            }
            headingMatch != null -> {
                appendSeparator(builder, extraBlank = builder.isNotEmpty())
                pendingBlankLine = false
                appendHeading(builder, headingMatch.groupValues[1].length, headingMatch.groupValues[2], palette)
            }
            else -> {
                appendSeparator(builder, extraBlank = pendingBlankLine)
                pendingBlankLine = false
                appendBodyLine(builder, rawLine, palette)
            }
        }
    }

    return builder
}

private fun appendSeparator(builder: SpannableStringBuilder, extraBlank: Boolean) {
    if (builder.isEmpty()) return
    builder.append('\n')
    if (extraBlank) builder.append('\n')
}

private fun appendCodeLine(
    builder: SpannableStringBuilder,
    line: String,
    palette: MarkdownThemePalette,
) {
    val start = builder.length
    builder.append(line.trimEnd())
    val end = builder.length
    if (end > start) {
        builder.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        builder.setSpan(ForegroundColorSpan(palette.accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        builder.setSpan(RelativeSizeSpan(INLINE_CODE_SCALE), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        builder.setSpan(
            LeadingMarginSpan.Standard(palette.quoteIndentPx, palette.quoteIndentPx),
            start,
            end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }
}

private fun appendHeading(
    builder: SpannableStringBuilder,
    level: Int,
    text: String,
    palette: MarkdownThemePalette,
) {
    val start = builder.length
    appendInlineMarkdown(builder, text.trim(), palette)
    val end = builder.length
    if (end <= start) return
    val scale = when (level) {
        1 -> HEADING_H1_SCALE
        2 -> HEADING_H2_SCALE
        else -> HEADING_H3_SCALE
    }
    builder.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    builder.setSpan(ForegroundColorSpan(palette.primaryColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    builder.setSpan(RelativeSizeSpan(scale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

private fun appendBodyLine(
    builder: SpannableStringBuilder,
    rawLine: String,
    palette: MarkdownThemePalette,
) {
    val bulletMatch = BULLET_LINE_REGEX.matchEntire(rawLine)
    if (bulletMatch != null) {
        val nested = bulletMatch.groupValues[1].length >= NESTED_SPACES_THRESHOLD
        appendBulletLine(builder, bulletMatch.groupValues[2].trim(), nested, palette)
        return
    }
    val orderedMatch = ORDERED_LINE_REGEX.matchEntire(rawLine)
    if (orderedMatch != null) {
        val (indent, number, content) = orderedMatch.destructured
        val nested = indent.length >= NESTED_SPACES_THRESHOLD
        appendOrderedLine(builder, number, content.trim(), nested, palette)
        return
    }
    val trimmed = rawLine.trim()
    if (trimmed.startsWith(">")) {
        appendQuoteLine(builder, trimmed.removePrefix(">").trim(), palette)
        return
    }
    appendInlineMarkdown(builder, trimmed, palette)
}

private fun appendBulletLine(
    builder: SpannableStringBuilder,
    content: String,
    nested: Boolean,
    palette: MarkdownThemePalette,
) {
    val start = builder.length
    val glyph = if (nested) "\u25E6 " else "\u2022 "
    builder.append(glyph)
    builder.setSpan(
        ForegroundColorSpan(palette.accentColor),
        start,
        start + glyph.length,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
    )
    appendInlineMarkdown(builder, content, palette)
    val end = builder.length
    val first = if (nested) palette.nestedIndentPx else palette.bulletIndentPx
    val rest = if (nested) palette.nestedHangingPx else palette.bulletHangingPx
    builder.setSpan(LeadingMarginSpan.Standard(first, rest), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

private fun appendOrderedLine(
    builder: SpannableStringBuilder,
    number: String,
    content: String,
    nested: Boolean,
    palette: MarkdownThemePalette,
) {
    val start = builder.length
    val prefix = "$number. "
    builder.append(prefix)
    builder.setSpan(
        ForegroundColorSpan(palette.primaryColor),
        start,
        start + prefix.length,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
    )
    builder.setSpan(
        StyleSpan(Typeface.BOLD),
        start,
        start + prefix.length,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
    )
    appendInlineMarkdown(builder, content, palette)
    val end = builder.length
    val first = if (nested) palette.nestedIndentPx else palette.bulletIndentPx
    val rest = if (nested) palette.nestedHangingPx else palette.bulletHangingPx
    builder.setSpan(LeadingMarginSpan.Standard(first, rest), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

private fun appendQuoteLine(
    builder: SpannableStringBuilder,
    content: String,
    palette: MarkdownThemePalette,
) {
    val start = builder.length
    appendInlineMarkdown(builder, content, palette)
    val end = builder.length
    if (end <= start) return
    builder.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    builder.setSpan(ForegroundColorSpan(palette.mutedColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    builder.setSpan(
        LeadingMarginSpan.Standard(palette.quoteIndentPx, palette.quoteIndentPx),
        start,
        end,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
    )
}

private fun appendInlineMarkdown(
    builder: SpannableStringBuilder,
    text: String,
    palette: MarkdownThemePalette,
) {
    var cursor = 0
    for (match in INLINE_TOKEN_REGEX.findAll(text)) {
        if (match.range.first > cursor) {
            builder.append(text, cursor, match.range.first)
        }
        appendInlineToken(builder, match, palette)
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        builder.append(text, cursor, text.length)
    }
}

private fun appendInlineToken(
    builder: SpannableStringBuilder,
    match: MatchResult,
    palette: MarkdownThemePalette,
) {
    val start = builder.length
    val code = match.groups[1]?.value
    val linkText = match.groups[2]?.value
    val bold = match.groups[4]?.value ?: match.groups[5]?.value
    val strike = match.groups[6]?.value
    val italic = match.groups[7]?.value ?: match.groups[8]?.value

    when {
        code != null -> {
            builder.append(code)
            val end = builder.length
            builder.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            builder.setSpan(ForegroundColorSpan(palette.accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            builder.setSpan(RelativeSizeSpan(INLINE_CODE_SCALE), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        linkText != null -> {
            builder.append(linkText)
            builder.setSpan(
                ForegroundColorSpan(palette.accentColor),
                start,
                builder.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        bold != null -> {
            appendInlineMarkdown(builder, bold, palette)
            val end = builder.length
            builder.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            builder.setSpan(ForegroundColorSpan(palette.primaryColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        strike != null -> {
            appendInlineMarkdown(builder, strike, palette)
            builder.setSpan(StrikethroughSpan(), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        italic != null -> {
            appendInlineMarkdown(builder, italic, palette)
            builder.setSpan(StyleSpan(Typeface.ITALIC), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}
