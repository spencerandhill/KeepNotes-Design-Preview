package com.keepnc.ui.notes

import com.keepnc.data.local.NoteEntity
import com.keepnc.data.settings.BoardOrdering
import com.keepnc.data.settings.NoteMetadataEdits

internal data class BoardDragCard(val id: Long, val favorite: Boolean)

/**
 * Transient drag state. Hovering computes the same reservations as a real save,
 * never writes to the database, and always starts from the original board.
 */
internal class BoardDragSession(
    val original: List<NoteEntity>,
    val source: BoardDragCard
) {
    val placementTime = System.currentTimeMillis()
    val group = original.filter { it.favorite == source.favorite }

    enum class Blocked { UNCHANGED, NEEDS_SYNC, INVALID_CONTENT }

    sealed interface Preview {
        val requestedSlot: Int?
        val displayNotes: List<NoteEntity>

        /** No committable move: display the untouched board. */
        data class Inactive(
            override val requestedSlot: Int?,
            override val displayNotes: List<NoteEntity>,
            val blocked: Blocked? = null
        ) : Preview

        /** Only this state can be saved on drop. */
        data class Ready(
            override val requestedSlot: Int,
            override val displayNotes: List<NoteEntity>,
            val proposedNotes: List<NoteEntity>
        ) : Preview
    }

    var preview: Preview = Preview.Inactive(null, original)
        private set

    fun hover(slot: Int?): Preview {
        if (slot == preview.requestedSlot) return preview
        preview = if (slot == null) Preview.Inactive(null, original) else calculate(slot)
        return preview
    }

    private fun calculate(slot: Int): Preview {
        val plan = when (val result = BoardOrdering.planPosition(group, source.id, slot, placementTime)) {
            BoardOrdering.MovePlan.Rejected -> return Preview.Inactive(slot, original, Blocked.UNCHANGED)
            BoardOrdering.MovePlan.NeedsSync -> return Preview.Inactive(slot, original, Blocked.NEEDS_SYNC)
            is BoardOrdering.MovePlan.Changes -> result
        }
        // Validate that Markdown can actually hold every reservation before showing a valid target.
        val changed = original.map { note ->
            val placement = plan.placements[note.id] ?: return@map note
            NoteMetadataEdits.withPlacement(note, placement.favorite, placement, note.id == plan.movedId)
                ?: return Preview.Inactive(slot, original, Blocked.INVALID_CONTENT)
        }
        val proposed = BoardOrdering.sort(changed)
        val byId = original.associateBy { it.id }
        return Preview.Ready(slot, proposed.map { byId.getValue(it.id) }, proposed)
    }
}
