package com.keepnc.ui.notes

import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import com.keepnc.data.settings.BoardOrdering
import com.keepnc.data.settings.BoardPlacement
import com.keepnc.data.settings.NoteColorMetadata
import org.junit.Assert.*
import org.junit.Test

class BoardDragSessionTest {
    private fun note(id: Long, date: Long, favorite: Boolean = false) =
        NoteEntity(id = id, serverId = id + 100, modified = date, content = "Note $id",
            favorite = favorite, syncStatus = SyncStatus.SYNCED)

    private fun board() = BoardOrdering.sort(listOf(
        note(1, 10), note(2, 20), note(3, 30), note(4, 40), note(5, 50, true)
    ))

    @Test
    fun `hover shifts cards immediately but original notes are untouched and exit restores them`() {
        val notes = board()
        val drag = BoardDragSession(notes, BoardDragCard(1, false))
        val first = drag.hover(0) as BoardDragSession.Preview.Ready
        assertEquals(listOf(5L, 1L, 4L, 3L, 2L), first.displayNotes.map { it.id })
        assertEquals(notes.toSet(), first.displayNotes.toSet())
        assertNull(NoteColorMetadata.placement(notes.last().content))
        val second = drag.hover(1) as BoardDragSession.Preview.Ready
        assertEquals(listOf(5L, 4L, 1L, 3L, 2L), second.displayNotes.map { it.id })
        assertEquals(second.displayNotes.map { it.id }, second.proposedNotes.map { it.id })
        assertEquals(1, NoteColorMetadata.placement(second.proposedNotes.first { it.id == 1L }.content)?.slot)
        assertTrue(drag.hover(null) is BoardDragSession.Preview.Inactive)
        assertEquals(notes, drag.preview.displayNotes)
        assertEquals(notes, drag.original)
    }

    @Test
    fun `fixed slots remain fixed and preview shows the resolved free slot`() {
        val notes = board().map {
            if (it.id == 3L) it.copy(content = NoteColorMetadata.withPlacement(it.content, false, BoardPlacement(false, 1, 1000L))!!)
            else it
        }
        val drag = BoardDragSession(notes, BoardDragCard(1, false))
        val preview = drag.hover(1) as BoardDragSession.Preview.Ready
        // Requested slot one is fixed; dragging up searches toward slot zero.
        assertEquals(listOf(5L, 1L, 3L, 4L, 2L), preview.displayNotes.map { it.id })
        assertEquals(0, NoteColorMetadata.placement(preview.proposedNotes.first { it.id == 1L }.content)?.slot)
        assertEquals(1, NoteColorMetadata.placement(preview.proposedNotes.first { it.id == 3L }.content)?.slot)
    }

    @Test
    fun `invalid hover never leaves a saveable preview`() {
        val notes = board()
        val drag = BoardDragSession(notes, BoardDragCard(1, false))
        assertTrue(drag.hover(0) is BoardDragSession.Preview.Ready)
        assertTrue(drag.hover(3) is BoardDragSession.Preview.Inactive)
        assertEquals(notes, drag.preview.displayNotes)
        assertTrue(drag.hover(99) is BoardDragSession.Preview.Inactive)
        val unsynced = notes.map { if (it.id == 4L) it.copy(serverId = null) else it }
        assertTrue(BoardDragSession(unsynced, BoardDragCard(1, false)).hover(0) is BoardDragSession.Preview.Ready)
        val invalid = notes.map { if (it.id == 1L) it.copy(content = "<!-- ncnotes:metadata v99\n-->\n\nNote") else it }
        assertEquals(BoardDragSession.Blocked.INVALID_CONTENT,
            (BoardDragSession(invalid, BoardDragCard(1, false)).hover(0) as BoardDragSession.Preview.Inactive).blocked)
    }
    @Test
    fun `reordering in favorites retains the dormant normal position`() {
        val previous = board().map {
            if (it.id == 1L) it.copy(content = NoteColorMetadata.withPlacement(it.content, false, BoardPlacement(false, 1, 1000L))!!, favorite = true)
            else it
        }.let(BoardOrdering::sort)
        val drag = BoardDragSession(previous, BoardDragCard(1, true))
        val preview = drag.hover(0) as BoardDragSession.Preview.Ready
        val content = preview.proposedNotes.first { it.id == 1L }.content
        assertEquals(1, NoteColorMetadata.placement(content, false)?.slot)
        assertEquals(0, NoteColorMetadata.placement(content, true)?.slot)
    }
}
