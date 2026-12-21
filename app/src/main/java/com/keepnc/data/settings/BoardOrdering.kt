package com.keepnc.data.settings

import com.keepnc.data.local.NoteEntity

/** Favorites first, then newest creation date; unknown dates last with a stable ID tie-break. */
object BoardOrdering {
    fun sort(notes: List<NoteEntity>): List<NoteEntity> {
        val creation = notes.associate { note ->
            note.id to (NoteColorMetadata.creation(note.content) ?: MetadataTime.fromSeconds(note.created))
        }
        return notes.sortedWith(compareByDescending<NoteEntity> { it.favorite }
            .thenByDescending { creation[it.id] }
            .thenByDescending { it.serverId ?: it.id }
            .thenByDescending { it.id })
    }
}
