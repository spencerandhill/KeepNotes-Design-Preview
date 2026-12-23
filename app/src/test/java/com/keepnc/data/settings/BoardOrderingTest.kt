package com.keepnc.data.settings

import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import org.junit.Assert.*
import org.junit.Test

class BoardOrderingTest {
    private fun note(id: Long, date: Long, favorite: Boolean = false, created: Long = date) =
        NoteEntity(id = id, serverId = id + 100, modified = date, content = NoteColorMetadata.create("Note $id", created, "android"),
            favorite = favorite, syncStatus = SyncStatus.SYNCED)
    private fun ids(notes: List<NoteEntity>) = BoardOrdering.sort(notes).map { it.id }
    private fun apply(notes: List<NoteEntity>, plan: BoardOrdering.MovePlan): List<NoteEntity> {
        val changes = (plan as BoardOrdering.MovePlan.Changes).placements
        return notes.map { n -> changes[n.id]?.let {
            n.copy(content = NoteColorMetadata.withPlacement(n.content, it.favorite, it)!!)
        } ?: n }
    }

    @Test
    fun `displayed creation time follows the same authoritative source as sorting`() {
        val n = note(1, date = 90000, created = 20000).copy(created = 30)
        assertEquals(30000L, BoardOrdering.creationTime(n))
        assertEquals(20000L, BoardOrdering.creationTime(n.copy(created = null)))
        assertEquals(20000L, BoardOrdering.creationTime(n.copy(serverId = null)))
        assertEquals(30000L, BoardOrdering.creationTime(n.copy(modified = 999999)))
        assertNull(BoardOrdering.creationTime(NoteEntity(modified = 99999)))
    }

    @Test
    fun `fixed card stays in slot when other notes or itself are edited`() {
        val notes = listOf(note(1,10), note(2,20), note(6,15), note(7,12))
        val moved = apply(notes, BoardOrdering.planDrop(notes, 1, 6, false))
        assertEquals(listOf(2L,1L,6L,7L), ids(moved))
        val edited = moved.map { n -> n.copy(modified = mapOf(6L to 100L, 1L to 200L, 2L to 5L)[n.id] ?: n.modified) }
        assertEquals(ids(moved), ids(edited))
        assertNull(NoteColorMetadata.placement(moved.first { it.id == 2L }.content))
    }

    @Test
    fun `automatic ordering ignores edits and uses known creation dates not modification dates`() {
        val notes = listOf(
            note(1, 200, created = 30),
            note(2, 100, created = 40),
            note(3, 300, created = 20)
        )
        assertEquals(listOf(2L, 1L, 3L), ids(notes))
        val edited = notes.map { n -> n.copy(
            modified = 1000L - n.modified,
            content = NoteColorMetadata.withAccent(
                NoteColorMetadata.preserveForEdit(n.content, "Edited ${n.id}"), CardAccent.SAGE
            )!!
        ) }
        assertEquals(ids(notes), ids(edited))
    }

    @Test
    fun `native creation takes priority over contradictory header dates`() {
        val older = note(1, 200000, created = 30000).copy(created = 10)
        val newest = note(2, 100000, created = 10000).copy(created = 30)
        val middle = note(3, 300000, created = 40000).copy(created = 20)
        val notes = listOf(older, newest, middle)
        assertEquals(listOf(2L, 3L, 1L), ids(notes))
        assertEquals(listOf(3L, 2L, 1L), ids(listOf(older, newest.copy(created = 0), middle)))
        val starred = notes.map { if (it.id == 1L) it.copy(favorite = true) else it }
        assertEquals(listOf(1L, 2L, 3L), ids(starred))
        assertEquals(ids(notes), ids(starred.map { it.copy(favorite = false) }))
        val placed = apply(notes, BoardOrdering.planPosition(notes, 2, 2, now = 100000))
        assertEquals(listOf(3L, 1L, 2L), ids(placed))
        assertEquals(ids(placed), ids(placed.map { it.copy(modified = 999999) }))
        val offline = note(4, 1, created = 50000).copy(serverId = null, created = 1)
        assertEquals(listOf(4L, 2L, 3L, 1L), ids(notes + offline))
    }

    @Test
    fun `raw and date-only creation dates are used without guessing from modified`() {
        val raw = NoteEntity(id = 1, content = "Raw", created = 1704153600L, modified = 1)
        val dayOnly = NoteEntity(id = 2, content = """<!-- ncnotes:metadata v1
created-date=2024-01-01
-->

Text""", modified = 99999)
        val unknown = NoteEntity(id = 3, content = "Unknown", modified = Long.MAX_VALUE)
        assertEquals(listOf(1L, 2L, 3L), ids(listOf(unknown, raw, dayOnly)))
        assertEquals(listOf(1L, 2L, 3L), ids(listOf(unknown.copy(modified = 1), raw, dayOnly)))
    }

    @Test
    fun `new arrivals reserve space above fixed slots and another drag does not displace them`() {
        val notes = listOf(note(1,10), note(2,20), note(6,15), note(7,12))
        val moved = apply(notes, BoardOrdering.planDrop(notes, 1, 6, false))
        val added = moved + note(8,140, created = Long.MAX_VALUE / 1000000)
        assertEquals(listOf(8L,2L,1L,6L,7L), ids(added))
        val next = apply(added, BoardOrdering.planDrop(added, 7, 8, false))
        assertEquals(listOf(7L,8L,1L,2L,6L), ids(next))
        assertEquals(2, ids(next).indexOf(1L))
        // Re-import from server with different device-local IDs.
        val imported = next.map { it.copy(id = it.id + 1000) }
        assertEquals(listOf(107L,108L,101L,102L,106L), BoardOrdering.sort(imported).map { it.serverId })
    }

    @Test
    fun `occupied slots cannot be displaced and reset returns to chronological order`() {
        val notes = listOf(note(1,10), note(2,20), note(6,15), note(7,12))
        val moved = apply(notes, BoardOrdering.planDrop(notes, 1, 6, false))
        val next = apply(moved, BoardOrdering.planDrop(moved, 7, 2, false))
        assertEquals(listOf(7L,1L,2L,6L), ids(next))
        assertEquals(BoardOrdering.MovePlan.Rejected, BoardOrdering.planDrop(next, 6, 1, false))
        val reset = next.map { if (it.id == 1L) it.copy(content = NoteColorMetadata.withPlacement(it.content, false, null)!!) else it }
        assertEquals(listOf(7L,2L,6L,1L), ids(reset))
    }

    @Test
    fun `deletion clamps positions and favorite groups remain independent`() {
        val notes = listOf(note(1,10), note(2,20), note(6,15), note(7,12),note(3,30,true))
        val moved = apply(notes, BoardOrdering.planDrop(notes, 2, 1, true))
        val deleted = moved.filterNot { it.id in setOf(1L,6L,7L) } + note(8,60)
        assertEquals(listOf(3L,8L,2L), ids(deleted))
        assertEquals(BoardOrdering.MovePlan.Rejected, BoardOrdering.planDrop(notes, 1, 3, false))
        val toggled = moved.map { if (it.id == 2L) it.copy(favorite = true) else it }
        assertEquals(listOf(3L,2L,6L,7L,1L), ids(toggled))
    }

    @Test
    fun `favorite and normal sections remember independent reservations when starred repeatedly`() {
        val notes = listOf(note(1,10), note(2,20), note(3,30), note(4,40,true), note(5,50,true))
        val normal = apply(notes, BoardOrdering.planPosition(notes, 1, 1))
        assertEquals(listOf(5L,4L,3L,1L,2L), ids(normal))
        val starred = normal.map { if (it.id == 1L) it.copy(favorite = true) else it }
        assertEquals(listOf(5L,4L,1L,3L,2L), ids(starred))
        val favoriteOrder = apply(starred, BoardOrdering.planPosition(starred, 1, 0))
        assertEquals(listOf(1L,5L,4L,3L,2L), ids(favoriteOrder))
        val content = favoriteOrder.first { it.id == 1L }.content
        assertEquals(1, NoteColorMetadata.placement(content, false)?.slot)
        assertEquals(0, NoteColorMetadata.placement(content, true)?.slot)
        val unstarred = favoriteOrder.map { if (it.id == 1L) it.copy(favorite = false) else it }
        assertEquals(ids(normal), ids(unstarred))
        val again = unstarred.map { if (it.id == 1L) it.copy(favorite = true) else it }
        assertEquals(ids(favoriteOrder), ids(again))
    }

    @Test
    fun `unpositioned notes return to chronological position when unstarred`() {
        val notes = listOf(note(1,10), note(2,20), note(3,30), note(4,40,true))
        val starred = notes.map { if (it.id == 2L) it.copy(favorite = true) else it }
        assertEquals(listOf(4L,2L,3L,1L), ids(starred))
        val unstarred = starred.map { if (it.id == 2L) it.copy(favorite = false) else it }
        assertEquals(ids(notes), ids(unstarred))
    }

    @Test
    fun `same second uses server id and offline new notes can be placed`() {
        val notes = listOf(note(1,10), note(2,10))
        assertEquals(listOf(2L,1L), ids(notes))
        assertTrue(BoardOrdering.planPosition(notes + note(3,15).copy(serverId = null), 1, 0) is BoardOrdering.MovePlan.Changes)
    }
}
