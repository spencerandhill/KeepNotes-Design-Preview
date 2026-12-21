package com.keepnc.data.settings

import com.keepnc.data.local.NoteEntity

/**
 * Fixed logical slots, rather than neighbor references. Automatic notes fill free slots by date.
 * New membership reserves additional room at the beginning, independent of edits to known notes.
 */
object BoardOrdering {
    private val byDate = compareByDescending<NoteEntity> { it.modified }
        .thenByDescending { it.serverId ?: it.id }.thenByDescending { it.id }

    fun activePlacement(note: NoteEntity): BoardPlacement? =
        NoteColorMetadata.placement(note.content, note.favorite)

    fun sort(notes: List<NoteEntity>): List<NoteEntity> {
        val (favorites, others) = notes.sortedWith(byDate).partition { it.favorite }
        return sortGroup(favorites) + sortGroup(others)
    }

    private data class Reservation(val note: NoteEntity, val requestedSlot: Int)

    private fun sortGroup(chronological: List<NoteEntity>): List<NoteEntity> {
        val fixed = chronological.mapNotNull { note ->
            activePlacement(note)?.let { placement ->
                val arrivals = chronological.count { it.serverId == null || it.serverId !in placement.knownIds }
                Reservation(note, placement.slot + arrivals)
            }
        }.sortedWith(compareBy<Reservation> { it.requestedSlot }
            .thenBy { it.note.serverId ?: it.note.id }.thenBy { it.note.id })
        if (fixed.isEmpty()) return chronological
        val slots = arrayOfNulls<NoteEntity>(chronological.size)
        val reserved = fixed.mapTo(hashSetOf()) { it.note.id }
        var earliest = 0
        fixed.forEachIndexed { index, (note, requested) ->
            // Deletions can shrink the group: fit remaining reservations without losing any note.
            val latest = slots.size - (fixed.size - index)
            val position = requested.coerceIn(earliest, latest)
            slots[position] = note
            earliest = position + 1
        }
        val remaining = chronological.filterNot { it.id in reserved }.iterator()
        return slots.map { it ?: remaining.next() }
    }

    fun planDrop(notes: List<NoteEntity>, from: Long, to: Long, after: Boolean): MovePlan {
        val source = notes.find { it.id == from } ?: return MovePlan.Rejected
        val group = sortGroup(notes.filter { it.favorite == source.favorite }.sortedWith(byDate))
        if (from == to || group.none { it.id == to }) return MovePlan.Rejected
        val target = group.filterNot { it.id == from }.indexOfFirst { it.id == to }
        val requested = if (after) target + 1 else target
        val direction = if (after) 1 else -1
        return plan(group, from, requested, direction)
    }

    fun planPosition(notes: List<NoteEntity>, id: Long, slot: Int): MovePlan {
        val source = notes.find { it.id == id } ?: return MovePlan.Rejected
        val group = sortGroup(notes.filter { it.favorite == source.favorite }.sortedWith(byDate))
        val current = group.indexOfFirst { it.id == id }
        val direction = if (slot > current) 1 else -1
        return plan(group, id, slot, direction)
    }

    private fun plan(group: List<NoteEntity>, id: Long, requested: Int, step: Int): MovePlan {
        val current = group.indexOfFirst { it.id == id }
        if (current < 0 || requested !in group.indices || current == requested) return MovePlan.Rejected
        if (group.size > BoardPlacement.MAX_GROUP_SIZE || group.any { it.serverId == null || it.serverId <= 0 })
            return MovePlan.NeedsSync
        val occupied = group.indices.filterTo(hashSetOf()) { index ->
            group[index].id != id && activePlacement(group[index]) != null
        }
        var slot = requested
        while (slot in occupied) slot += step
        if (slot !in group.indices || slot == current) return MovePlan.Rejected
        val known = group.mapTo(hashSetOf()) { it.serverId!! }
        val favorite = group[current].favorite
        // Rebase older reservations to their CURRENT positions when taking a new snapshot,
        // so a subsequent drag never moves an already reserved card.
        val updates = occupied.associate { index ->
            group[index].id to BoardPlacement(favorite, index, known)
        }.toMutableMap()
        updates[id] = BoardPlacement(favorite, slot, known)
        return MovePlan.Changes(updates)
    }

    sealed interface MovePlan {
        data class Changes(val placements: Map<Long, BoardPlacement>) : MovePlan
        data object Rejected : MovePlan
        data object NeedsSync : MovePlan
    }
}
