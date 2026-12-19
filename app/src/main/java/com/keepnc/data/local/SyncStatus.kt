package com.keepnc.data.local

/**
 * Tracks whether a note has been synced with the Nextcloud server.
 *
 * DIRTY carries a full local text edit; the individual metadata states carry only the fields
 * that need merging into the latest complete server document.
 * Persisted by name, including the existing color/order states.
 */
enum class SyncStatus(
    val pendingColor: Boolean = false,
    val pendingOrder: Boolean = false,
    val pendingFavorite: Boolean = false
) {
    SYNCED,
    DIRTY,
    COLOR_DIRTY(pendingColor = true),
    ORDER_DIRTY(pendingOrder = true),
    COLOR_ORDER_DIRTY(pendingColor = true, pendingOrder = true),
    FAVORITE_DIRTY(pendingFavorite = true),
    COLOR_FAVORITE_DIRTY(pendingColor = true, pendingFavorite = true),
    ORDER_FAVORITE_DIRTY(pendingOrder = true, pendingFavorite = true),
    COLOR_ORDER_FAVORITE_DIRTY(pendingColor = true, pendingOrder = true, pendingFavorite = true),
    PENDING_DELETE;

    val metadataDirty: Boolean get() = pendingColor || pendingOrder || pendingFavorite

    fun withMetadataChange(color: Boolean = false, order: Boolean = false, favorite: Boolean = false): SyncStatus {
        if (this == DIRTY || this == PENDING_DELETE) return this
        return entries.first {
            it != DIRTY && it != PENDING_DELETE &&
                it.pendingColor == (color || pendingColor) &&
                it.pendingOrder == (order || pendingOrder) &&
                it.pendingFavorite == (favorite || pendingFavorite)
        }
    }
}
