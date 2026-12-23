package com.keepnc.data.settings

import com.keepnc.data.local.NoteEntity

/**
 * Fixed logical slots, rather than neighbor references. Automatic notes fill free slots by date.
 * New membership reserves additional room at the beginning, independent of edits to known notes.
 */
object BoardOrdering {
    internal fun creationTime(note: NoteEntity): Long? {
        // The server's file creation time is authoritative once the note exists there.
        val native = MetadataTime.fromSeconds(note.created)
        return if (note.serverId != null) native ?: NoteColorMetadata.creation(note.content)
        else NoteColorMetadata.creation(note.content) ?: native
    }

    private fun chronological(notes: List<NoteEntity>): List<NoteEntity> {
        val creations = notes.associate { it.id to creationTime(it) }
        return notes.sortedWith(compareByDescending<NoteEntity> { creations[it.id] }
            .thenByDescending { it.serverId ?: it.id }.thenByDescending { it.id })
    }

    fun activePlacement(note: NoteEntity): BoardPlacement? =
        NoteColorMetadata.placement(note.content, note.favorite)

    fun sort(notes: List<NoteEntity>): List<NoteEntity> {
        val (favorites, others) = chronological(notes).partition { it.favorite }
        return sortGroup(favorites) + sortGroup(others)
    }

    private data class Reservation(val note: NoteEntity, val requestedSlot: Int)

    private fun sortGroup(chronological: List<NoteEntity>): List<NoteEntity> {
        val creations = chronological.associate { it.id to creationTime(it) }
        val fixed = chronological.mapNotNull { note ->
            activePlacement(note)?.let { placement ->
                val arrivals = chronological.count { (creations[it.id] ?: 0L) > placement.orderedAt }
                Reservation(note, (placement.slot.toLong() + arrivals).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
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

    fun planDrop(notes: List<NoteEntity>, from: Long, to: Long, after: Boolean, now: Long = System.currentTimeMillis()): MovePlan {
        val source = notes.find { it.id == from } ?: return MovePlan.Rejected
        val group = sortGroup(chronological(notes.filter { it.favorite == source.favorite }))
        if (from == to || group.none { it.id == to }) return MovePlan.Rejected
        val target = group.filterNot { it.id == from }.indexOfFirst { it.id == to }
        val requested = if (after) target + 1 else target
        val direction = if (after) 1 else -1
        return plan(group, from, requested, direction, now)
    }

    fun planPosition(notes: List<NoteEntity>, id: Long, slot: Int, now: Long = System.currentTimeMillis()): MovePlan {
        val source = notes.find { it.id == id } ?: return MovePlan.Rejected
        val group = sortGroup(chronological(notes.filter { it.favorite == source.favorite }))
        val current = group.indexOfFirst { it.id == id }
        val direction = if (slot > current) 1 else -1
        return plan(group, id, slot, direction, now)
    }

    private fun plan(group: List<NoteEntity>, id: Long, requested: Int, step: Int, now: Long): MovePlan {
        val current = group.indexOfFirst { it.id == id }
        if (current < 0 || requested !in group.indices || current == requested) return MovePlan.Rejected
        val occupied = group.indices.filterTo(hashSetOf()) { index ->
            group[index].id != id && activePlacement(group[index]) != null
        }
        var slot = requested
        while (slot in occupied) slot += step
        if (slot !in group.indices || slot == current) return MovePlan.Rejected
        val favorite = group[current].favorite
        val anchor = placementTime(group, now)
        // Keep existing reservations unchanged when possible. Only displaced
        // reservations must be rebased to protect their current visible slots.
        val creations = group.map { creationTime(it) ?: 0L }
        val updates = mutableMapOf<Long, BoardPlacement>()
        for (index in occupied.sorted()) {
            val note = group[index]
            val previous = activePlacement(note)!!
            val sameSlot = previous.slot.toLong() + creations.count { it > previous.orderedAt } == index.toLong()
            if (!sameSlot) updates[note.id] = BoardPlacement(favorite, index, orderedAt = anchor)
        }
        updates[id] = BoardPlacement(favorite, slot, orderedAt = anchor)
        return MovePlan.Changes(updates, id)
    }

    /** Observe all known creation and order times when choosing a new UTC anchor. */
    internal fun placementTime(notes: List<NoteEntity>, now: Long): Long {
        val latest = notes.flatMap { note ->
            val meta = NoteColorMetadata.metadata(NoteColorMetadata.split(note.content))
            listOfNotNull(creationTime(note), meta?.other?.revision, meta?.favorite?.revision)
        }
            .maxOrNull() ?: 0L
        return maxOf(now, latest + 1)
    }

    sealed interface MovePlan {
        data class Changes(val placements: Map<Long, BoardPlacement>, val movedId: Long) : MovePlan
        data object Rejected : MovePlan
    }
}
