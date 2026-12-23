package com.keepnc.ui.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BoardDropAreaTest {
    // The second column fills up while the tall first card is still visible.
    private val areas = listOf(
        BoardDropArea(0, 0, 0, 100, 240),
        BoardDropArea(1, 100, 0, 200, 80),
        BoardDropArea(2, 100, 80, 200, 140),
        BoardDropArea(3, 100, 140, 200, 220),
        BoardDropArea(4, 100, 220, 200, 320)
    )

    @Test
    fun `different heights resolve the actual visible card instead of a row`() {
        assertEquals(0, areas.slotAt(50f, 160f))
        assertEquals(3, areas.slotAt(150f, 160f))
        assertEquals(4, areas.slotAt(150f, 250f))
    }

    @Test
    fun `short column tail and outside bounds are not drop targets`() {
        assertNull(areas.slotAt(50f, 250f))
        assertNull(areas.slotAt(-1f, 40f))
        assertNull(areas.slotAt(200f, 40f))
        assertNull(emptyList<BoardDropArea>().slotAt(50f, 40f))
    }

    @Test
    fun `adjacent cards at a shared edge resolve uniquely`() {
        assertEquals(1, areas.slotAt(100f, 79f))
        assertEquals(2, areas.slotAt(100f, 80f))
    }

    @Test
    fun `coordinates refreshed after scrolling retain the logical slot`() {
        val scrolled = areas.map { it.copy(top = it.top - 100, bottom = it.bottom - 100) }
        assertEquals(3, scrolled.slotAt(150f, 60f))
        assertEquals(0, scrolled.slotAt(50f, 60f))
    }
}
