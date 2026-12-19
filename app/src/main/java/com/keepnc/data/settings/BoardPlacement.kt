package com.keepnc.data.settings

/**
 * A zero-based reserved slot in a favorite group, and its membership snapshot (server file IDs).
 * The snapshot distinguishes arrivals from changes to the modification time of existing notes.
 * Only manually placed notes carry this metadata.
 */
data class BoardPlacement(val favorite: Boolean, val slot: Int, val knownIds: Set<Long>) {
    fun encode(): String = "v1:${if (favorite) "f" else "o"}:$slot:${knownIds.sorted().joinToString(",")}"

    companion object {
        const val MAX_GROUP_SIZE = 3000

        fun decode(raw: String?): BoardPlacement? {
            val fields = raw?.split(':', limit = 4) ?: return null
            if (fields.size != 4 || fields[0] != "v1" || fields[1] !in listOf("f", "o")) return null
            val slot = fields[2].toIntOrNull()?.takeIf { it in 0 until MAX_GROUP_SIZE } ?: return null
            val ids = fields[3].split(',')
            if (ids.size !in 1..MAX_GROUP_SIZE) return null
            val known = ids.map { it.toLongOrNull()?.takeIf { id -> id > 0 } ?: return null }.toSet()
            return BoardPlacement(fields[1] == "f", slot, known)
        }
    }
}
