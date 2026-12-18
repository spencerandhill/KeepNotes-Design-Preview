package com.keepnc.data.settings

import androidx.annotation.StringRes
import com.keepnc.R

/** Board appearance, independently of the system/light/dark theme. */
enum class CardStyle(
    val key: String,
    @StringRes val labelRes: Int,
    val radiusDp: Int,
    val paddingDp: Int,
    val gapDp: Int,
    val strokeDp: Int,
    val previewLines: Int,
    val fontBoostSp: Float
) {
    SOFT("soft", R.string.card_style_soft, 20, 14, 5, 0, 9, 1f),
    OUTLINE("outline", R.string.card_style_outline, 14, 14, 5, 1, 8, 1f),
    COMPACT("compact", R.string.card_style_compact, 10, 10, 3, 1, 6, 0f),
    CLASSIC("classic", R.string.card_style_classic, 3, 12, 2, 1, 8, 0f);

    companion object {
        val DEFAULT = SOFT
        fun fromKey(key: String?): CardStyle = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}
