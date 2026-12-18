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
}
