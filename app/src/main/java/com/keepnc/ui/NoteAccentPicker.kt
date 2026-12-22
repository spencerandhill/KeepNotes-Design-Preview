package com.keepnc.ui

import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import com.keepnc.R
import com.keepnc.data.settings.CardAccent

/** Shared color picker for the board and the editor. */
internal fun showNoteAccentPicker(anchor: View, selected: CardAccent?, onSelected: (CardAccent) -> Unit) {
    val context = anchor.context
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * density + 0.5f).toInt()
    val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(4), dp(20), dp(4))
    }
    val scroll = ScrollView(context).apply { addView(list) }
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.action_card_accent)
        .setView(scroll)
        .setNegativeButton(R.string.cancel, null)
        .create()
    CardAccent.entries.forEach { accent ->
        val backgroundColor = if (accent == CardAccent.DEFAULT)
            MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorSurface)
            else Color.parseColor(if (dark) accent.darkHex else accent.lightHex)
        val foreground = if (accent == CardAccent.DEFAULT)
            MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorOnSurface)
            else Color.parseColor(CardAccent.customForegroundHex(dark))
        val option = MaterialRadioButton(context).apply {
            text = context.getString(accent.labelRes)
            setTextColor(foreground)
            buttonTintList = ColorStateList.valueOf(foreground)
            isChecked = accent == selected
            minHeight = dp(48)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(backgroundColor)
            }
            setOnClickListener {
                dialog.dismiss()
                onSelected(accent)
            }
        }
        list.addView(option, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
    }
    dialog.show()
}
