package com.keepnc.data.settings

/** A zero-based reserved slot in a favorite group, anchored to its placement time. */
data class BoardPlacement(val favorite: Boolean, val slot: Int, val orderedAt: Long)
