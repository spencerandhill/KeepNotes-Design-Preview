package com.keepnc.data.settings

import org.junit.Assert.*
import org.junit.Test

class NoteColorMetadataTest {
    private val now = 1797859200000L

    @Test fun `one leading block preserves exact Markdown including line endings`() {
        val text = "# Heading\r\n\r\n- [ ] Milk  \r\n- [x] Bread\r\n"
        val result = NoteColorMetadata.create(text, now, "android")
        assertTrue(result.startsWith("<!-- ncnotes:metadata v3\n"))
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

    @Test fun `legacy color and order migrate without touching text or inventing origin`() {
        val text = "Text\n\n<!-- unrelated -->\n\n<!-- ncnotes:color=future -->\n\n<!-- ncnotes:order=v2:o:1:11,12,13.f:0:11,20 -->"
        val migrated = NoteColorMetadata.initialize(text, now, now - 1000)!!
        val parts = NoteColorMetadata.split(migrated)
        assertEquals("Text\n\n<!-- unrelated -->", parts.body)
        assertEquals("future", parts.key)
        assertEquals("unknown", parts.metadata?.createdBy)
        assertEquals(now - 1000, parts.metadata?.createdAt)
        assertEquals(now, parts.metadata?.modifiedAt)
        assertNull(parts.metadata?.reorderedAt)
        assertEquals(1, NoteColorMetadata.placement(migrated, false)?.slot)
        assertEquals(0, NoteColorMetadata.placement(migrated, true)?.slot)
        assertEquals(migrated, NoteColorMetadata.initialize(migrated, now, now - 1000))
    }

    @Test fun `known creation in YAML is preserved without deleting YAML`() {
        val body = "---\ncreated: 2026-01-01T10:00:00Z\n---\n\nText"
        val parts = NoteColorMetadata.split(NoteColorMetadata.initialize(body, now)!!)
        assertEquals(body, parts.body)
        assertEquals(MetadataTime.decode("2026-01-01T10:00:00Z"), parts.metadata?.createdAt)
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
        assertNull(NoteColorMetadata.initialize(content, now))
        assertNull(NoteColorMetadata.withPlacement(content, false, BoardPlacement(false, 0, orderedAt = now)))
        val legacy = "Text\n\n<!-- ncnotes:order=v99:future -->"
        assertNull(NoteColorMetadata.initialize(legacy, now))
        assertEquals("Edited\n\n<!-- ncnotes:order=v99:future -->", NoteColorMetadata.preserveForEdit(legacy, "Edited"))
    }
}
