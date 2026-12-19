package com.keepnc.ui.notes

import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import com.keepnc.data.settings.BoardOrdering
import com.keepnc.data.settings.NoteColorMetadata

internal data class BoardDragCard(val id: Long, val favorite: Boolean)

/**
 * Transient drag state. Hovering computes the same reservations as a real save,
 * never writes to the database, and always starts from the original board.
 */
internal class BoardDragSession(
    val original: List<NoteEntity>,
    val source: BoardDragCard
) {
    val group = original.filter { it.favorite == source.favorite }

    enum class Blocked { UNCHANGED, NEEDS_SYNC, INVALID_CONTENT }

    data class Preview(
        val requestedSlot: Int?,
        val displayNotes: List<NoteEntity>,
        val proposedNotes: List<NoteEntity>?,
        val blocked: Blocked? = null
    ) {
        val valid: Boolean get() = proposedNotes != null
    }

    var preview = Preview(null, original, null)
        private set

    fun hover(slot: Int?): Preview {
        if (slot == preview.requestedSlot) return preview
        preview = if (slot == null) Preview(null, original, null) else calculate(slot)
        return preview
    }

    private fun calculate(slot: Int): Preview {
        val plan = when (val result = BoardOrdering.planPosition(group, source.id, slot)) {
            BoardOrdering.MovePlan.Rejected -> return Preview(slot, original, null, Blocked.UNCHANGED)
            BoardOrdering.MovePlan.NeedsSync -> return Preview(slot, original, null, Blocked.NEEDS_SYNC)
            is BoardOrdering.MovePlan.Changes -> result.placements
        }
        // Validate that Markdown can actually hold every reservation before showing a valid target.
        val changed = original.map { note ->
            val placement = plan[note.id] ?: return@map note
            val content = NoteColorMetadata.withPlacement(note.content, placement.favorite, placement)
                ?: return Preview(slot, original, null, Blocked.INVALID_CONTENT)
            if (content == note.content) note else note.copy(content = content, syncStatus =
                if (note.serverId == null) SyncStatus.DIRTY else note.syncStatus.withMetadataChange(order = true))
        }
        val proposed = BoardOrdering.sort(changed)
        val byId = original.associateBy { it.id }
        return Preview(slot, proposed.map { byId.getValue(it.id) }, proposed)
    }
}
