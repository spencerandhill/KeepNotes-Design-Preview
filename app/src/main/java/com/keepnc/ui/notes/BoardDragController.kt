package com.keepnc.ui.notes

import android.graphics.Rect
import android.view.DragEvent
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.keepnc.data.local.NoteEntity
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One listener on the whole board, not on recycled/moving cards.
 * Freeze visible drop regions while preview cards move. Refresh them when edge scrolling
 * reveals more notes; hit testing uses card bounds, not imaginary equal-height rows.
 */
internal class BoardDragController(
    private val recycler: RecyclerView,
    private val adapter: NoteCardAdapter,
    private val canDrag: () -> Boolean,
    private val onDragStateChanged: (Boolean) -> Unit,
    private val onCommit: (BoardDragSession, BoardDragSession.Preview.Ready) -> Unit,
    private val onBlocked: (BoardDragSession.Blocked) -> Unit
) : View.OnDragListener {
    private var session: BoardDragSession? = null
    private var pointerX = 0f
    private var pointerY = 0f
    private var inside = false
    private var lastHitX = Float.NaN
    private var lastHitY = Float.NaN
    private val density = recycler.resources.displayMetrics.density
    private val rect = Rect()
    private var dropAreas = emptyList<BoardDropArea>()

    private val edgeScroll = object : Runnable {
        override fun run() {
            if (session == null || !inside) return
            val edge = 56 * density
            val speed = when {
                pointerY < edge -> -((edge - pointerY) / edge * 13 * density).roundToInt()
                pointerY > recycler.height - edge ->
                    ((pointerY - recycler.height + edge) / edge * 13 * density).roundToInt()
                else -> 0
            }
            if (!lastHitX.isNaN() && speed != 0 && recycler.canScrollVertically(if (speed > 0) 1 else -1)) {
                recycler.scrollBy(0, speed)
                // RecyclerView attaches the next batch as it scrolls. Capture the
                // new viewport, then keep those regions stable during preview moves.
                if (captureDropAreas()) updateHover()
            }
            recycler.postDelayed(this, 16L)
        }
    }

    init { recycler.setOnDragListener(this) }

    override fun onDrag(v: View, event: DragEvent): Boolean {
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                val card = event.localState as? BoardDragCard ?: return false
                if (!canDrag() || session != null) return false
                val notes = adapter.snapshotNotes()
                if (notes.none { it.id == card.id && it.favorite == card.favorite }) return false
                recycler.stopScroll()
                session = BoardDragSession(notes, card)
                if (!captureDropAreas() || dropAreas.isEmpty()) {
                    stopTracking()
                    return false
                }
                lastHitX = Float.NaN
                lastHitY = Float.NaN
                adapter.showDragPreview(notes, card.id, false)
                onDragStateChanged(true)
                return true
            }
            DragEvent.ACTION_DRAG_ENTERED -> {
                if (session == null) return false
                inside = true
                recycler.removeCallbacks(edgeScroll)
                recycler.postDelayed(edgeScroll, 16L)
            }
            DragEvent.ACTION_DRAG_LOCATION -> {
                if (session == null) return false
                inside = true
                pointerX = event.x
                pointerY = event.y
                if (dropAreas.isEmpty() && !captureDropAreas()) return true
                // Do not change the destination just because the preview reflowed.
                if (pointerMoved()) updateHover()
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                inside = false
                recycler.removeCallbacks(edgeScroll)
                lastHitX = Float.NaN
                lastHitY = Float.NaN
                dropAreas = emptyList()
                session?.let { show(it, null) }
            }
            DragEvent.ACTION_DROP -> {
                val active = session ?: return false
                pointerX = event.x
                pointerY = event.y
                val last = active.preview
                // Commit only a position actually previewed. If Android delivers a final location
                // outside that area, do not silently save a different position.
                val stillValid = inside && pointerInsideBoard() &&
                    !recycler.hasPendingAdapterUpdates() &&
                    (!pointerMoved() || hitSlot() == last.requestedSlot)
                stopTracking()
                if (stillValid && last is BoardDragSession.Preview.Ready) {
                    adapter.acceptDragPreview()
                    onCommit(active, last)
                    onDragStateChanged(false)
                    return true
                }
                adapter.finishDragPreview()
                onDragStateChanged(false)
                if (stillValid && last is BoardDragSession.Preview.Inactive) {
                    val blocked = last.blocked
                    if (blocked != null && blocked != BoardDragSession.Blocked.UNCHANGED)
                        onBlocked(blocked)
                }
                return false
            }
            DragEvent.ACTION_DRAG_ENDED -> cancel()
            else -> return false
        }
        return true
    }

    private fun updateHover() {
        val active = session ?: return
        lastHitX = pointerX
        lastHitY = pointerY
        show(active, hitSlot())
    }

    private fun show(active: BoardDragSession, slot: Int?) {
        val previous = active.preview
        val next = active.hover(slot)
        if (previous !== next) adapter.showDragPreview(next.displayNotes, active.source.id, next is BoardDragSession.Preview.Ready)
    }

    /**
     * Capture actual decorated card rectangles, including margins. Only the dragged
     * note's section is a valid target; the shorter column's empty tail is not.
     * Adapter positions are read only when the layout and adapter agree.
     */
    private fun captureDropAreas(): Boolean {
        val active = session ?: return false
        if (recycler.hasPendingAdapterUpdates()) return false
        val layout = recycler.layoutManager ?: return false
        dropAreas = buildList {
            for (i in 0 until recycler.childCount) {
                val child = recycler.getChildAt(i)
                val position = recycler.getChildAdapterPosition(child)
                val item = adapter.itemAt(position) as? NoteBoardItem.Card ?: continue
                if (item.note.favorite != active.source.favorite) continue
                val slot = adapter.groupSlotAt(position) ?: continue
                if (slot !in active.group.indices) continue
                layout.getDecoratedBoundsWithMargins(child, rect)
                // When a fixed reservation resolves a requested slot differently,
                // holding the ghost after scrolling should retain that request.
                val target = if (item.note.id == active.source.id)
                    active.preview.requestedSlot ?: slot else slot
                add(BoardDropArea(target, rect.left, rect.top, rect.right, rect.bottom))
            }
        }
        return true
    }

    private fun hitSlot(): Int? =
        if (pointerInsideBoard()) dropAreas.slotAt(pointerX, pointerY) else null

    private fun pointerInsideBoard(): Boolean =
        pointerX >= 0 && pointerX < recycler.width && pointerY >= 0 && pointerY < recycler.height

    private fun pointerMoved(): Boolean =
        lastHitX.isNaN() || abs(pointerX - lastHitX) >= 2 * density ||
            abs(pointerY - lastHitY) >= 2 * density

    /** A changed snapshot invalidates the drag rather than silently saving a different order. */
    fun onNotesChanged(notes: List<NoteEntity>) {
        if (session?.let { it.original != notes } == true) cancel()
    }

    fun cancel(): Boolean {
        if (session == null) return false
        stopTracking()
        adapter.finishDragPreview()
        onDragStateChanged(false)
        return true
    }

    private fun stopTracking() {
        session = null
        inside = false
        dropAreas = emptyList()
        recycler.removeCallbacks(edgeScroll)
    }

    fun dispose() {
        cancel()
        recycler.setOnDragListener(null)
    }
}
