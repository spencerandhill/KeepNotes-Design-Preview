package com.keepnc.ui.notes

import com.keepnc.data.local.NoteEntity

enum class NoteSection { FAVORITES, OTHER }

sealed interface NoteBoardItem {
    data class Header(val section: NoteSection, val separated: Boolean = false) : NoteBoardItem
    data class Card(val note: NoteEntity) : NoteBoardItem
}

/**
 * Partition every result list (including search and categories) by favorite status.
 * Maintain the input ordering within each section; omit empty sections.
 */
fun buildNoteBoardItems(notes: List<NoteEntity>): List<NoteBoardItem> = buildList {
    val (favorites, others) = notes.partition { it.favorite }
    if (favorites.isNotEmpty()) {
        add(NoteBoardItem.Header(NoteSection.FAVORITES))
        favorites.forEach { add(NoteBoardItem.Card(it)) }
    }
    if (others.isNotEmpty()) {
        add(NoteBoardItem.Header(NoteSection.OTHER, separated = favorites.isNotEmpty()))
        others.forEach { add(NoteBoardItem.Card(it)) }
    }
}
