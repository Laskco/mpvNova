@file:Suppress("MatchingDeclarationName")

package app.mpvnova.player

import androidx.annotation.StringRes

internal data class Hi10pFallbackOption(
    val value: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val descRes: Int,
    val compactLabel: String,
)

internal val HI10P_FALLBACK_OPTIONS = listOf(
    Hi10pFallbackOption(
        MPVView.SHIELD_DECODER_FALLBACK_DEFAULT,
        R.string.shield_fallback_default_title,
        R.string.shield_fallback_default_desc,
        "Stock",
    ),
    Hi10pFallbackOption(
        MPVView.SHIELD_DECODER_FALLBACK_COPY,
        R.string.shield_fallback_light_title,
        R.string.shield_fallback_light_desc,
        "Light",
    ),
)

internal fun hi10pFallbackOption(value: String?): Hi10pFallbackOption {
    val normalized = value.toHi10pFallbackTuning()
    return HI10P_FALLBACK_OPTIONS.firstOrNull { it.value == normalized }
        ?: HI10P_FALLBACK_OPTIONS.first()
}
