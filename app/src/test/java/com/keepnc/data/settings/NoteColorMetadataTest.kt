package com.keepnc.data.settings

import org.junit.Assert.*
import org.junit.Test

class NoteColorMetadataTest {
    private val now = 1797859200000L

    @Test fun `one leading block preserves exact Markdown including line endings`() {
        val text = "# Heading\r\n\r\n- [ ] Milk  \r\n- [x] Bread\r\n"
        val result = NoteColorMetadata.create(text, now, "android")
        assertTrue(result.startsWith("<!-- ncnotes:metadata v1\n"))
        assertEquals(text, NoteColorMetadata.split(result).body)
        val changed = NoteColorMetadata.withAccent(result, CardAccent.SKY)!!
        assertEquals(text, NoteColorMetadata.split(changed).body)
        assertEquals(CardAccent.SKY, NoteColorMetadata.accent(changed))
        assertEquals("android", NoteColorMetadata.split(changed).metadata?.createdBy)
        assertEquals(now, NoteColorMetadata.creation(changed))
        assertEquals(text, NoteColorMetadata.split(NoteColorMetadata.withAccent(changed, CardAccent.DEFAULT)!!).body)
    }

    @Test fun `literal marker in fenced code is ordinary Markdown and header is safe`() {
        val text = "```markdown\n\n<!-- ncnotes:color=sage -->"
        assertEquals(text, NoteColorMetadata.split(text).body)
        val colored = NoteColorMetadata.withAccent(text, CardAccent.SKY)!!
        assertEquals(text, NoteColorMetadata.split(colored).body)
        assertEquals(CardAccent.SKY, NoteColorMetadata.accent(colored))
    }

    @Test fun `unmanaged text including former suffix markers is left alone until an actual edit`() {
        val text = "Text\n\n<!-- ncnotes:color=sage -->\n\n<!-- ncnotes:order=v1:o:1:11,12,13 -->"
        assertEquals(text, NoteColorMetadata.split(text).body)
        assertNull(NoteColorMetadata.split(text).metadata)
        assertEquals(text, NoteColorMetadata.withAccent(text, CardAccent.DEFAULT))
        val colored = NoteColorMetadata.withAccent(text, CardAccent.SKY, now)!!
        assertEquals(text, NoteColorMetadata.split(colored).body)
        assertEquals(now, NoteColorMetadata.split(colored).metadata?.modifiedAt)
    }

    @Test fun `only V1 metadata is supported and old headers are not changed`() {
        val current = NoteColorMetadata.create("Text", now, "web", CardAccent.SAGE)
            .replace("\n-->", "\ncreated-date=2020-03-19\n-->")
        val edited = NoteColorMetadata.preserveForEdit(current, "Changed", now + 1)
        assertTrue(edited.startsWith("<!-- ncnotes:metadata v1\n"))
        assertEquals("2020-03-19", NoteColorMetadata.split(edited).metadata?.extra?.get("created-date"))
        assertEquals(CardAccent.SAGE, NoteColorMetadata.accent(edited))
        val old = current.replaceFirst("metadata v1", "metadata v3")
        assertTrue(NoteColorMetadata.split(old).unsupported)
        assertEquals(old, NoteColorMetadata.split(old).body)
        assertNull(NoteColorMetadata.withAccent(old, CardAccent.SKY))
    }

    @Test fun `retired order fields are removed without changing other bytes or creating new fields`() {
        val current = NoteColorMetadata.create("Body\r\n\r\norder-other=literal", now, "web", CardAccent.SAGE)
            .replace("\n-->", "\nfuture-field=example\n-->").replace("\n", "\r\n")
        val old = current.replace("\r\n-->", "\r\nreordered-at=unknown\r\norder-other=auto\r\norder-favorite=auto\r\n-->")
        assertEquals(current, NoteColorMetadata.withoutRetiredOrder(old))
        assertNull(NoteColorMetadata.withoutRetiredOrder(current))
        assertEquals(now, NoteColorMetadata.creation(old))
        val edited = NoteColorMetadata.preserveForEdit(old, "Edited", now + 100)
        assertEquals(now, NoteColorMetadata.creation(edited))
        assertEquals(CardAccent.SAGE, NoteColorMetadata.accent(edited))
        assertFalse(edited.contains("order-other="))
        assertFalse(edited.contains("reordered-at="))
        assertFalse(edited.contains("order-favorite="))
        assertEquals("example", NoteColorMetadata.split(edited).metadata?.extra?.get("future-field"))
    }

    @Test fun `unknown versions are not silently replaced`() {
        val content = "<!-- ncnotes:metadata v99\nfuture=value\n-->\n\nNote"
        assertNull(NoteColorMetadata.withAccent(content, CardAccent.SAGE))
        assertNull(NoteColorMetadata.withoutRetiredOrder(content))
    }
}
