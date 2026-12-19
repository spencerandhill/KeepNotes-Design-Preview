package com.keepnc.data.settings

import org.junit.Assert.*
import org.junit.Test

class NoteColorMetadataTest {
    @Test fun `metadata round trip retains exact user Markdown`() {
        val text = "# Heading\r\n\r\n- [ ] Milk  \r\n- [x] Bread\r\n"
        val result = NoteColorMetadata.withAccent(text, CardAccent.SAGE)!!
        assertEquals(text, NoteColorMetadata.split(result).body)
        assertEquals(CardAccent.SAGE, NoteColorMetadata.accent(result))
        val changed = NoteColorMetadata.withAccent(result, CardAccent.SKY)!!
        assertEquals(text, NoteColorMetadata.split(changed).body)
        assertEquals(text, NoteColorMetadata.withAccent(changed, CardAccent.DEFAULT))
    }

    @Test fun `literal marker inside fenced code is ordinary Markdown`() {
        val text = "```markdown\n\n<!-- ncnotes:color=sage -->"
        assertEquals(text, NoteColorMetadata.split(text).body)
        assertNull(NoteColorMetadata.split(text).key)
        assertNull(NoteColorMetadata.withAccent(text, CardAccent.SKY))
    }

    @Test fun `other comments and unknown values survive normal editing`() {
        val text = "Text\n\n<!-- unrelated -->\n\n<!-- ncnotes:color=future -->"
        assertEquals("future", NoteColorMetadata.split(text).key)
        assertEquals("Text changed\n\n<!-- ncnotes:color=future -->", NoteColorMetadata.preserveForEdit(text, "Text changed"))
        assertEquals("Text\n\n<!-- unrelated -->", NoteColorMetadata.withAccent(text, CardAccent.DEFAULT))
    }

    @Test fun `color does not replace content or decorate empty notes`() {
        assertNull(NoteColorMetadata.withAccent("", CardAccent.SAGE))
        assertNull(NoteColorMetadata.withAccent("   ", CardAccent.SAGE))
        assertEquals("Text", NoteColorMetadata.withAccent("Text", CardAccent.DEFAULT))
    }

    @Test fun `color and order are independent invisible markers and survive editing`() {
        val body = "# Title\n\n- [ ] Task\n"
        val placement = BoardPlacement(false, 1, setOf(101L,102L,103L))
        val colored = NoteColorMetadata.withAccent(body, CardAccent.SAGE)!!
        val both = NoteColorMetadata.withOrder(colored, placement.encode())!!
        assertEquals(body, NoteColorMetadata.split(both).body)
        assertEquals(CardAccent.SAGE, NoteColorMetadata.accent(both))
        assertEquals(placement, NoteColorMetadata.placement(both))
        val edited = NoteColorMetadata.preserveForEdit(both, "Changed")
        assertEquals("Changed", NoteColorMetadata.split(edited).body)
        assertEquals(placement, NoteColorMetadata.placement(edited))
        assertEquals(CardAccent.SAGE, NoteColorMetadata.accent(edited))
        val resetOrder = NoteColorMetadata.withOrder(both, null)!!
        assertEquals(colored, resetOrder)
        val resetColor = NoteColorMetadata.withAccent(both, CardAccent.DEFAULT)!!
        assertEquals(placement, NoteColorMetadata.placement(resetColor))
        assertEquals(body, NoteColorMetadata.withOrder(resetColor, null))
    }

    @Test fun `order examples inside fenced code remain ordinary content`() {
        val text = "Example\n\n```\n\n<!-- ncnotes:order=v1:o:0:1,2 -->"
        assertNull(NoteColorMetadata.placement(text))
        assertEquals(text, NoteColorMetadata.split(text).body)
        assertNull(NoteColorMetadata.withOrder(text, "v1:o:1:1,2"))
    }
    @Test
    fun `two section positions coexist inside one hidden comment and reset independently`() {
        val body = "Note"
        val other = BoardPlacement(false, 1, setOf(11L, 12L, 13L))
        val favorite = BoardPlacement(true, 0, setOf(11L, 20L))
        val colored = NoteColorMetadata.withAccent(body, CardAccent.SAGE)!!
        val first = NoteColorMetadata.withPlacement(colored, false, other)!!
        assertEquals(other.encode(), NoteColorMetadata.split(first).order)
        val both = NoteColorMetadata.withPlacement(first, true, favorite)!!
        assertEquals("v2:o:1:11,12,13.f:0:11,20", NoteColorMetadata.split(both).order)
        assertEquals(body, NoteColorMetadata.split(both).body)
        assertEquals(CardAccent.SAGE, NoteColorMetadata.accent(both))
        assertEquals(other, NoteColorMetadata.placement(both, false))
        assertEquals(favorite, NoteColorMetadata.placement(both, true))
        val edited = NoteColorMetadata.preserveForEdit(both, "Edited")
        assertEquals(other, NoteColorMetadata.placement(edited, false))
        assertEquals(favorite, NoteColorMetadata.placement(edited, true))
        val reset = NoteColorMetadata.withPlacement(edited, true, null)!!
        assertEquals(other.encode(), NoteColorMetadata.split(reset).order)
        assertNull(NoteColorMetadata.placement(reset, true))
        assertEquals(other, NoteColorMetadata.placement(reset, false))
    }

    @Test
    fun `unknown order versions stay intact rather than being silently replaced`() {
        val content = NoteColorMetadata.withOrder("Note", "v99:future")!!
        assertNull(NoteColorMetadata.withPlacement(content, false, BoardPlacement(false, 0, setOf(1L))))
        assertNull(NoteColorMetadata.withPlacement(content, false, null))
        assertEquals("v99:future", NoteColorMetadata.split(content).order)
    }
}
