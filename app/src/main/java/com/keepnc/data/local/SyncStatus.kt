package com.keepnc.data.local

/**
 * Tracks whether a note has been synced with the Nextcloud server.
 *
 * - SYNCED: note is identical to what the server has
 * - DIRTY: note was edited locally and needs to be pushed (optimistic update)
 * - COLOR_DIRTY / ORDER_DIRTY / COLOR_ORDER_DIRTY: metadata edits, merged into latest server Markdown
 * - PENDING_DELETE: note was deleted locally; if it has a serverId, delete it on server too
 */
enum class SyncStatus {
    SYNCED,
    DIRTY,
    COLOR_DIRTY,
    ORDER_DIRTY,
    COLOR_ORDER_DIRTY,
    PENDING_DELETE;

    val pendingColor: Boolean get() = this == COLOR_DIRTY || this == COLOR_ORDER_DIRTY
    val pendingOrder: Boolean get() = this == ORDER_DIRTY || this == COLOR_ORDER_DIRTY
    val metadataDirty: Boolean get() = pendingColor || pendingOrder

    fun withMetadataChange(color: Boolean = false, order: Boolean = false): SyncStatus = when {
        this == DIRTY || this == PENDING_DELETE -> this
        (color || pendingColor) && (order || pendingOrder) -> COLOR_ORDER_DIRTY
        color || pendingColor -> COLOR_DIRTY
        order || pendingOrder -> ORDER_DIRTY
        else -> this
    }
}
