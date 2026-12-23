package com.keepnc.ui

import android.widget.TextView
import androidx.core.view.isVisible
import com.keepnc.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Render a known creation time, never substituting the modification time. */
internal fun TextView.showCreationDate(timestamp: Long?, includeLabel: Boolean = false) {
    val date = timestamp?.let {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(resources.configuration.locales[0])
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(it))
    }
    isVisible = date != null
    val label = date?.let { context.getString(R.string.note_created_date, it) }
    contentDescription = label
    text = if (includeLabel) label.orEmpty() else date.orEmpty()
}
