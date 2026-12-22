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

    @Test fun `both independent order records keep their timestamps and reset writes a tombstone`() {
        val text = NoteColorMetadata.create("Note", now - 1000, "web")
        val normal = BoardPlacement(false, 1, orderedAt = now)
        val favorite = BoardPlacement(true, 0, orderedAt = now + 100)
        val first = NoteColorMetadata.withPlacement(text, false, normal)!!
        val both = NoteColorMetadata.withPlacement(first, true, favorite)!!
        assertEquals(normal, NoteColorMetadata.placement(both, false))
        assertEquals(favorite, NoteColorMetadata.placement(both, true))
        val edited = NoteColorMetadata.preserveForEdit(both, "Edited", now + 200)
        assertEquals("Edited", NoteColorMetadata.split(edited).body)
        assertEquals(now + 200, NoteColorMetadata.split(edited).metadata?.modifiedAt)
        assertEquals(now + 100, NoteColorMetadata.split(edited).metadata?.reorderedAt)
        val reset = NoteColorMetadata.withPlacement(edited, true, null, now + 300)!!
        assertNull(NoteColorMetadata.placement(reset, true))
        assertEquals(normal, NoteColorMetadata.placement(reset, false))
        assertEquals(now + 300, NoteColorMetadata.split(reset).metadata?.favorite?.revision)
        val merged = NoteColorMetadata.mergeForSync(both, reset, null, metadataOnly = true)!!
        assertNull(NoteColorMetadata.placement(merged, true))
    }

    @Test fun `new positions and text changes merge independently across devices`() {
        val baseline = NoteColorMetadata.create("Original", now - 1000, "android")
        val local = NoteColorMetadata.withPlacement(baseline, false, BoardPlacement(false, 2, orderedAt = now))!!
        val changed = NoteColorMetadata.preserveForEdit(baseline, "Remote text", now + 10)
        val remote = NoteColorMetadata.withPlacement(changed, true, BoardPlacement(true, 1, orderedAt = now + 20))!!
        val merged = NoteColorMetadata.mergeForSync(local, remote, null, metadataOnly = true, mergeColor = false)!!
        assertEquals("Remote text", NoteColorMetadata.split(merged).body)
        assertEquals(2, NoteColorMetadata.placement(merged, false)?.slot)
        assertEquals(1, NoteColorMetadata.placement(merged, true)?.slot)
    }

    @Test fun `unknown versions are not silently replaced`() {
        val content = "<!-- ncnotes:metadata v99\nfuture=value\n-->\n\nNote"
        assertNull(NoteColorMetadata.withPlacement(content, false, BoardPlacement(false, 0, orderedAt = now)))
    }
}
