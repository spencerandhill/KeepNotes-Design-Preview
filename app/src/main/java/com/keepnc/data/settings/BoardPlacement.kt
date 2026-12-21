package com.keepnc.data.settings

/**
 * A zero-based reserved slot in a favorite group, and its membership snapshot (server file IDs).
 * The snapshot distinguishes arrivals from changes to the modification time of existing notes.
 * Only manually placed notes carry this metadata.
 */
data class BoardPlacement(
    val favorite: Boolean,
    val slot: Int,
    val knownIds: Set<Long> = emptySet(),
    val orderedAt: Long? = null
) {
    fun encode(): String = "v1:${encodeSection()}"

    internal fun encodeSection(): String =
        "${if (favorite) "f" else "o"}:$slot:${knownIds.sorted().joinToString(",")}"

    companion object {
        const val MAX_GROUP_SIZE = 3000

        fun decode(raw: String?): BoardPlacement? {
            if (raw == null || !raw.startsWith("v1:")) return null
            return decodeSection(raw.removePrefix("v1:"))
        }

        internal fun decodeSection(raw: String): BoardPlacement? {
            val fields = raw.split(':', limit = 3)
            if (fields.size != 3 || fields[0] !in listOf("f", "o")) return null
            val slot = fields[1].toIntOrNull()?.takeIf { it in 0 until MAX_GROUP_SIZE } ?: return null
            val ids = fields[2].split(',')
            if (ids.size !in 1..MAX_GROUP_SIZE) return null
            val known = ids.map { it.toLongOrNull()?.takeIf { id -> id > 0 } ?: return null }.toSet()
            return BoardPlacement(fields[0] == "f", slot, known)
        }
    }
}
