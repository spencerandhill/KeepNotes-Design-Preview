package com.keepnc.data.settings

import com.keepnc.data.local.MetadataField
import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus

/**
 * Pure local note transformations shared by drag previews and repository writes.
 * A metadata-only edit keeps the date and all other note fields unchanged.
 * Null means the Markdown cannot safely hold the requested metadata.
 */
internal object NoteMetadataEdits {
    fun withAccent(note: NoteEntity, accent: CardAccent): NoteEntity? {
        val content = NoteColorMetadata.withAccent(note.content, accent, MetadataTime.fromSeconds(note.modified), MetadataTime.fromSeconds(note.created)) ?: return null
        return withContent(note, content, MetadataField.COLOR)
    }

    fun withPlacement(note: NoteEntity, favorite: Boolean, placement: BoardPlacement?, userMoved: Boolean = true): NoteEntity? {
        val content = NoteColorMetadata.withPlacement(note.content, favorite, placement,
            userMoved = userMoved, modified = MetadataTime.fromSeconds(note.modified), created = MetadataTime.fromSeconds(note.created)) ?: return null
        return withContent(note, content, MetadataField.ORDER)
    }

    fun withFavorite(note: NoteEntity, favorite: Boolean): NoteEntity {
        if (note.favorite == favorite) return note
        return note.copy(
            favorite = favorite,
            syncStatus = dirtyStatus(note, MetadataField.FAVORITE),
            editBaseFavorite = note.editBaseFavorite ?: note.favorite.takeIf { note.serverId != null }
        )
    }

    private fun withContent(note: NoteEntity, content: String, field: MetadataField): NoteEntity {
        if (note.content == content) return note
        return note.copy(content = content, syncStatus = dirtyStatus(note, field))
    }

    private fun dirtyStatus(note: NoteEntity, field: MetadataField): SyncStatus =
        if (note.serverId == null) SyncStatus.DIRTY else note.syncStatus.withMetadataChange(field)
}
