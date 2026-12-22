package com.keepnc.ui.editor

import android.content.res.Configuration
import android.graphics.Color
import android.view.View
import com.google.android.material.color.MaterialColors
import com.keepnc.data.settings.CardAccent

/** The editor uses the same note colors as the board, but keeps neutral app controls. */
internal data class EditorNoteColors(
    val background: Int,
    val foreground: Int,
    val secondary: Int,
    val link: Int,
    val label: Int
) {
    companion object {
        fun resolve(view: View, accent: CardAccent): EditorNoteColors {
            val dark = (view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            if (accent != CardAccent.DEFAULT) {
                val foreground = Color.parseColor(CardAccent.customForegroundHex(dark))
                val secondary = Color.parseColor(CardAccent.customSecondaryHex(dark))
                return EditorNoteColors(
                    Color.parseColor(if (dark) accent.darkHex else accent.lightHex),
                    foreground, secondary, foreground, secondary
                )
            }
            val primary = MaterialColors.getColor(view, com.google.android.material.R.attr.colorPrimary)
            return EditorNoteColors(
                MaterialColors.getColor(view, com.google.android.material.R.attr.colorSurface),
                MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurface),
                MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurfaceVariant),
                primary, primary
            )
        }
    }
}
