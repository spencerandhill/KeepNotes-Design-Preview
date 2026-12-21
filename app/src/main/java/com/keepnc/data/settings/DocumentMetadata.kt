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

internal data class DocumentMetadata(
    val createdBy: String = "unknown",
    val createdAt: Long? = null,
    val modifiedAt: Long? = null,
    val color: String? = null,
    val colorAt: Long? = null,
    val extra: Map<String, String> = emptyMap()
) {
    /** Preserve independent metadata even when the local editor also changed the whole body. */
    fun merge(remote: DocumentMetadata, preferLocalColor: Boolean = false): DocumentMetadata {
        val localColor = if (colorAt != remote.colorAt) (colorAt ?: 0) > (remote.colorAt ?: 0)
            else if (preferLocalColor) true else (color ?: "") >= (remote.color ?: "")
        return copy(
            createdBy = if (remote.createdBy != "unknown") remote.createdBy else createdBy,
            createdAt = remote.createdAt ?: createdAt,
            modifiedAt = listOfNotNull(modifiedAt, remote.modifiedAt).maxOrNull(),
            color = if (localColor) color else remote.color,
            colorAt = if (localColor) colorAt else remote.colorAt,
            extra = remote.extra + extra
        )
    }
}
