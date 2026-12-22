package com.keepnc.ui.editor

import org.junit.Assert.*
import org.junit.Test

class PreviewCursorTest {
    @Test
    fun `plain text and stripped title map precisely`() {
        val raw = "Shopping\n\nMilk and bread"
        assertEquals(10, PreviewCursor.body(raw, "Shopping").start)
        assertEquals(raw.indexOf("and"), PreviewCursor.sourceOffset(raw, "Shopping", "Milk and bread", 5))
        assertEquals(raw.length, PreviewCursor.sourceOffset(raw, "Shopping", "Milk and bread", 14))
    }

    @Test
    fun `formatted text maps into original source without stripping Markdown`() {
        val raw = "Title\n\nBuy **fresh apples** today"
        val rendered = "Buy fresh apples today"
        assertEquals(raw.indexOf("apples"), PreviewCursor.sourceOffset(raw, "Title", rendered, rendered.indexOf("apples")))
    }

    @Test
    fun `empty preview can still open at end of source`() {
        assertEquals(5, PreviewCursor.sourceOffset("Title", "Title", "", 0))
        assertEquals(0, PreviewCursor.sourceOffset("", "", "", 0))
    }

    @Test
    fun `only checkbox margin toggles in either text direction`() {
        assertTrue(PreviewCursor.inCheckboxMargin(20f, 35f, 1, 32f))
        assertFalse(PreviewCursor.inCheckboxMargin(40f, 35f, 1, 32f))
        assertFalse(PreviewCursor.inCheckboxMargin(35f, 35f, 1, 32f))
        assertTrue(PreviewCursor.inCheckboxMargin(60f, 35f, -1, 32f))
        assertFalse(PreviewCursor.inCheckboxMargin(30f, 35f, -1, 32f))
    }
}
