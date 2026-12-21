package com.keepnc.data.local

/** Independently mergeable changes, as opposed to a full local text edit. */
enum class MetadataField { COLOR, FAVORITE }

/**
 * Tracks pending synchronization. Room persists the enum names; the database migration removes retired order-only states without discarding color/favorite edits.
 * DIRTY means the entire local document must be pushed; PENDING_DELETE takes precedence.
 */
enum class SyncStatus(vararg fields: MetadataField) {
    SYNCED,
    DIRTY,
    COLOR_DIRTY(MetadataField.COLOR),
    FAVORITE_DIRTY(MetadataField.FAVORITE),
    COLOR_FAVORITE_DIRTY(MetadataField.COLOR, MetadataField.FAVORITE),
    PENDING_DELETE;

    val pendingFields: Set<MetadataField> = fields.toSet()
    val metadataDirty: Boolean get() = pendingFields.isNotEmpty()

    fun withMetadataChange(field: MetadataField): SyncStatus {
        if (this == DIRTY || this == PENDING_DELETE) return this
        val updated = pendingFields + field
        return entries.first { it.pendingFields == updated }
    }
}
