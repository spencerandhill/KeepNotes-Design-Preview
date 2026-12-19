package com.keepnc.data.settings

/**
 * Independent reservations for the two board sections.
 * Keep the original v1 representation whenever only one section has a reservation.
 * v2 is used only when both sections have been manually positioned:
 * v2:o:slot:ids.f:slot:ids
 */
data class BoardPlacements(
    val other: BoardPlacement? = null,
    val favorite: BoardPlacement? = null
) {
    fun forGroup(isFavorite: Boolean): BoardPlacement? = if (isFavorite) favorite else other

    fun withGroup(isFavorite: Boolean, placement: BoardPlacement?): BoardPlacements {
        require(placement == null || placement.favorite == isFavorite)
        return if (isFavorite) copy(favorite = placement) else copy(other = placement)
    }

    fun encode(): String? = when {
        other == null -> favorite?.encode()
        favorite == null -> other.encode()
        else -> "v2:${other.encode().removePrefix("v1:")}.${favorite.encode().removePrefix("v1:")}"
    }

    companion object {
        /** Null is an empty history; malformed/unknown formats must not be overwritten. */
        fun decode(raw: String?): BoardPlacements? {
            if (raw == null) return BoardPlacements()
            BoardPlacement.decode(raw)?.let { return BoardPlacements().withGroup(it.favorite, it) }
            if (!raw.startsWith("v2:")) return null
            val groups = raw.removePrefix("v2:").split('.')
            if (groups.size != 2) return null
            val other = BoardPlacement.decode("v1:${groups[0]}") ?: return null
            val favorite = BoardPlacement.decode("v1:${groups[1]}") ?: return null
            if (other.favorite || !favorite.favorite) return null
            return BoardPlacements(other, favorite)
        }
    }
}
