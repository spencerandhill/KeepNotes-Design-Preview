package com.keepnc.ui.notes

/** A logical insertion slot at the position of a visible masonry card. */
internal data class BoardDropArea(
    val slot: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

/** Half-open bounds ensure that adjacent cards never both match a pointer. */
internal fun List<BoardDropArea>.slotAt(x: Float, y: Float): Int? =
    firstOrNull { x >= it.left && x < it.right && y >= it.top && y < it.bottom }?.slot
