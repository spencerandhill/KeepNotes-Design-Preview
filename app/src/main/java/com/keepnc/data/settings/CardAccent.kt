package com.keepnc.data.settings

import androidx.annotation.StringRes
import com.keepnc.R

/** Explicit per-note presentation color, stored in Markdown metadata. */
enum class CardAccent(
    val key: String,
    @StringRes val labelRes: Int,
    val lightHex: String,
    val darkHex: String
) {
    DEFAULT("default", R.string.card_accent_default, "#FFFFFF", "#25282B"),
    SAGE("sage", R.string.card_accent_sage, "#E2EFDE", "#293C32"),
    SKY("sky", R.string.card_accent_sky, "#DFEBFA", "#293C51"),
    SAND("sand", R.string.card_accent_sand, "#F6EACF", "#473B29"),
    ROSE("rose", R.string.card_accent_rose, "#F7E2E5", "#4B333C"),
    LAVENDER("lavender", R.string.card_accent_lavender, "#EAE4F6", "#3C3451"),
    AQUA("aqua", R.string.card_accent_aqua, "#DDF1EE", "#243F40");

    companion object {
        fun fromKey(key: String?): CardAccent = entries.firstOrNull { it.key == key } ?: DEFAULT

        // Custom accent backgrounds use the same text palette in the picker and on cards.
        fun customForegroundHex(dark: Boolean): String = if (dark) "#F4F2EF" else "#202722"
        fun customSecondaryHex(dark: Boolean): String = if (dark) "#E2DEDA" else "#35443D"
    }
}
