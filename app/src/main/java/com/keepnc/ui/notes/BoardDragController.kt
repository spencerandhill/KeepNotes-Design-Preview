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
 * Hit testing uses logical grid slots and layout bounds, not animated card translations.
 */
internal class BoardDragController(
    private val recycler: RecyclerView,
    private val adapter: NoteCardAdapter,
    private val canDrag: () -> Boolean,
    private val onDragStateChanged: (Boolean) -> Unit,
    private val onCommit: (BoardDragSession, BoardDragSession.Preview) -> Unit,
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
                updateHover()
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
                session = BoardDragSession(notes, card)
                lastHitX = Float.NaN
                lastHitY = Float.NaN
                recycler.stopScroll()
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
                // Don't let animated, variable-height rows change the target under a stationary finger.
                if (lastHitX.isNaN() || abs(pointerX - lastHitX) >= 2 * density ||
                    abs(pointerY - lastHitY) >= 2 * density) {
                    updateHover()
                }
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                inside = false
                recycler.removeCallbacks(edgeScroll)
                lastHitX = Float.NaN
                lastHitY = Float.NaN
                session?.let { show(it, null) }
            }
            DragEvent.ACTION_DROP -> {
                val active = session ?: return false
                pointerX = event.x
                pointerY = event.y
                val last = active.preview
                // Commit only a position actually previewed. If Android delivers a final location
                // outside that area, do not silently save a different position.
                val moved = lastHitX.isNaN() || abs(pointerX - lastHitX) >= 2 * density ||
                    abs(pointerY - lastHitY) >= 2 * density
                val stillValid = inside && pointerX >= 0 && pointerX < recycler.width &&
                    pointerY >= 0 && pointerY < recycler.height &&
                    (!moved || hitSlot(active) == last.requestedSlot)
                stopTracking()
                if (stillValid && last.valid) {
                    adapter.acceptDragPreview()
                    onCommit(active, last)
                    onDragStateChanged(false)
                    return true
                }
                adapter.finishDragPreview()
                onDragStateChanged(false)
                if (stillValid && last.blocked != null && last.blocked != BoardDragSession.Blocked.UNCHANGED)
                    onBlocked(last.blocked)
                return false
            }
            DragEvent.ACTION_DRAG_ENDED -> cancel()
            else -> return false
        }
        return true
    }

    private fun updateHover() {
        val active = session ?: return
        // RecyclerView may have a pending layout after a move. Its previous layout positions
        // still describe the same grid slots, independent of which note occupies them.
        lastHitX = pointerX
        lastHitY = pointerY
        show(active, hitSlot(active))
    }

    private fun show(active: BoardDragSession, slot: Int?) {
        val previous = active.preview
        val next = active.hover(slot)
        if (previous !== next) adapter.showDragPreview(next.displayNotes, active.source.id, next.valid)
    }

    /** Cards in each row occupy logical cells; gaps and a last half-empty row are droppable. */
    private fun hitSlot(active: BoardDragSession): Int? {
        if (pointerX < 0 || pointerX >= recycler.width || pointerY < 0 || pointerY >= recycler.height)
            return null
        val layout = recycler.layoutManager ?: return null
        var position = RecyclerView.NO_POSITION
        var distance = Float.MAX_VALUE
        for (i in 0 until recycler.childCount) {
            val child = recycler.getChildAt(i)
            val index = recycler.getChildLayoutPosition(child)
            if (index == RecyclerView.NO_POSITION) continue
            layout.getDecoratedBoundsWithMargins(child, rect)
            if (pointerY < rect.top || pointerY >= rect.bottom) continue
            val item = adapter.itemAt(index)
            if (item !is NoteBoardItem.Card || item.note.favorite != active.source.favorite) continue
            val dx = abs(pointerX - rect.exactCenterX())
            if (dx < distance) {
                distance = dx
                position = index
            }
        }
        if (position == RecyclerView.NO_POSITION) return null
        // Headers and group sizes remain unchanged throughout the preview.
        val groupStart = if (active.source.favorite) 1 else
            active.original.count { it.favorite }.let { if (it == 0) 1 else it + 2 }
        return (position - groupStart).takeIf { it in active.group.indices }
    }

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
        recycler.removeCallbacks(edgeScroll)
    }

    fun dispose() {
        cancel()
        recycler.setOnDragListener(null)
    }
}
