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
        val creations = chronological.associate { it.id to NoteColorMetadata.creation(it.content) }
        val fixed = chronological.mapNotNull { note ->
            activePlacement(note)?.let { placement ->
                val arrivals = if (placement.orderedAt != null) {
                    chronological.count { (creations[it.id] ?: 0L) > placement.orderedAt }
                } else {
                    chronological.count { it.serverId == null || it.serverId !in placement.knownIds }
                }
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
        val group = sortGroup(notes.filter { it.favorite == source.favorite }.sortedWith(byDate))
        if (from == to || group.none { it.id == to }) return MovePlan.Rejected
        val target = group.filterNot { it.id == from }.indexOfFirst { it.id == to }
        val requested = if (after) target + 1 else target
        val direction = if (after) 1 else -1
        return plan(group, from, requested, direction, now)
    }

    fun planPosition(notes: List<NoteEntity>, id: Long, slot: Int, now: Long = System.currentTimeMillis()): MovePlan {
        val source = notes.find { it.id == id } ?: return MovePlan.Rejected
        val group = sortGroup(notes.filter { it.favorite == source.favorite }.sortedWith(byDate))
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
        // Keep existing reservations unchanged when possible. Only legacy or displaced
        // reservations must be rebased to protect their current visible slots.
        val creations = group.map { NoteColorMetadata.creation(it.content) ?: 0L }
        val updates = mutableMapOf<Long, BoardPlacement>()
        for (index in occupied.sorted()) {
            val note = group[index]
            val previous = activePlacement(note)!!
            val sameSlot = previous.orderedAt?.let { time ->
                previous.slot.toLong() + creations.count { it > time } == index.toLong()
            } ?: false
            if (!sameSlot) updates[note.id] = BoardPlacement(favorite, index, orderedAt = anchor)
        }
        updates[id] = BoardPlacement(favorite, slot, orderedAt = anchor)
        return MovePlan.Changes(updates, id)
    }

    /** Observe all known creation and order times when choosing a new UTC anchor. */
    internal fun placementTime(notes: List<NoteEntity>, now: Long): Long {
        val latest = notes.mapNotNull { NoteColorMetadata.metadata(NoteColorMetadata.split(it.content)) }
            .flatMap { listOfNotNull(it.createdAt, it.other.revision, it.favorite.revision) }
            .maxOrNull() ?: 0L
        return maxOf(now, latest + 1)
    }

    /**
     * Resolve legacy reservations on the unmodified board before replacing their snapshots.
     * Dormant reservations are resolved as if that card returned to its former section.
     */
    internal fun migrateLegacy(notes: List<NoteEntity>, now: Long): Map<Long, String> {
        val board = sort(notes)
        val anchor = placementTime(notes, now)
        return buildMap {
            for (note in notes) {
                val parts = NoteColorMetadata.split(note.content)
                var meta = NoteColorMetadata.metadata(parts, MetadataTime.fromSeconds(note.modified)) ?: continue
                var changed = false
                for (favorite in listOf(false, true)) {
                    val old = meta.order(favorite).placement ?: continue
                    if (old.orderedAt != null) continue
                    val group = if (note.favorite == favorite) board.filter { it.favorite == favorite }
                        else sort(notes.filter { it.favorite == favorite && it.id != note.id } + note.copy(favorite = favorite))
                    val slot = group.indexOfFirst { it.id == note.id }
                    if (slot < 0) continue
                    val record = SectionOrder(BoardPlacement(favorite, slot, orderedAt = anchor), anchor)
                    meta = meta.withOrder(favorite, record)
                    changed = true
                }
                if (changed) put(note.id, NoteColorMetadata.write(parts.body, meta))
            }
        }
    }

    sealed interface MovePlan {
        data class Changes(val placements: Map<Long, BoardPlacement>, val movedId: Long) : MovePlan
        data object Rejected : MovePlan
        data object NeedsSync : MovePlan
    }
}
