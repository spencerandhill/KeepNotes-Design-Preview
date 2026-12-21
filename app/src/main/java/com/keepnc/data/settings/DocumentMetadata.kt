package com.keepnc.data.settings

import java.time.Instant
import java.time.format.DateTimeFormatterBuilder

/** UTC instants are shared with the web client, at millisecond precision. */
internal object MetadataTime {
    private val format = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
    fun encode(value: Long?): String = value?.let { format.format(Instant.ofEpochMilli(it)) } ?: "unknown"
    fun decode(value: String?): Long? = runCatching { Instant.parse(value).toEpochMilli() }
        .getOrNull()?.takeIf { it in 1..253402300799999L }
    fun fromSeconds(value: Long?): Long? = value?.takeIf { it in 1..253402300799L }?.times(1000)
}

/** A reset is a timestamped tombstone so a concurrent stale placement cannot resurrect it. */
internal data class SectionOrder(val placement: BoardPlacement? = null, val revision: Long? = null) {
    fun encode(): String = when {
        placement?.orderedAt != null -> "${placement.slot}@${MetadataTime.encode(placement.orderedAt)}"
        placement != null -> "legacy:${placement.encode()}"
        revision != null -> "auto@${MetadataTime.encode(revision)}"
        else -> "auto"
    }

    /** Changes in the two sections are resolved independently; equal times use a stable tie break. */
    fun merge(other: SectionOrder): SectionOrder {
        val comparison = (revision ?: 0L).compareTo(other.revision ?: 0L)
        return when {
            comparison > 0 -> this
            comparison < 0 -> other
            this == other -> this
            revision == null && placement == null -> other
            other.revision == null && other.placement == null -> this
            encode() >= other.encode() -> this
            else -> other
        }
    }

    companion object {
        fun decode(raw: String, favorite: Boolean): SectionOrder? {
            if (raw == "auto") return SectionOrder()
            if (raw.startsWith("legacy:")) {
                val placement = BoardPlacement.decode(raw.removePrefix("legacy:")) ?: return null
                return if (placement.favorite == favorite) SectionOrder(placement) else null
            }
            val fields = raw.split('@', limit = 2)
            if (fields.size != 2) return null
            val time = MetadataTime.decode(fields[1]) ?: return null
            if (fields[0] == "auto") return SectionOrder(revision = time)
            val slot = fields[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            return SectionOrder(BoardPlacement(favorite, slot, orderedAt = time), time)
        }
    }
}

internal data class DocumentMetadata(
    val createdBy: String = "unknown",
    val createdAt: Long? = null,
    val modifiedAt: Long? = null,
    val reorderedAt: Long? = null,
    val color: String? = null,
    val colorAt: Long? = null,
    val other: SectionOrder = SectionOrder(),
    val favorite: SectionOrder = SectionOrder(),
    val extra: Map<String, String> = emptyMap()
) {
    fun order(isFavorite: Boolean): SectionOrder = if (isFavorite) favorite else other

    fun withOrder(isFavorite: Boolean, order: SectionOrder): DocumentMetadata =
        if (isFavorite) copy(favorite = order) else copy(other = order)

    /** Preserve independent metadata even when the local editor also changed the whole body. */
    fun merge(remote: DocumentMetadata, preferLocalColor: Boolean = false): DocumentMetadata {
        val localColor = if (colorAt != remote.colorAt) (colorAt ?: 0) > (remote.colorAt ?: 0)
            else if (preferLocalColor) true else (color ?: "") >= (remote.color ?: "")
        return copy(
            createdBy = if (remote.createdBy != "unknown") remote.createdBy else createdBy,
            createdAt = remote.createdAt ?: createdAt,
            modifiedAt = listOfNotNull(modifiedAt, remote.modifiedAt).maxOrNull(),
            reorderedAt = listOfNotNull(reorderedAt, remote.reorderedAt).maxOrNull(),
            color = if (localColor) color else remote.color,
            colorAt = if (localColor) colorAt else remote.colorAt,
            other = other.merge(remote.other),
            favorite = favorite.merge(remote.favorite),
            extra = remote.extra + extra
        )
    }
}
