package com.keepnc.data.settings

import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import org.junit.Assert.*
import org.junit.Test

class NoteMetadataEditsTest {
    private val original = NoteEntity(
        id = 1L, serverId = 101L, title = "Title", content = NoteColorMetadata.create("Title\n\nMarkdown", 123000, "android"),
        category = "Category", etag = "tag", modified = 123L, syncStatus = SyncStatus.SYNCED
    )

    @Test
    fun `combined changes preserve the document date and unrelated fields`() {
        val placement = BoardPlacement(false, 1, 124000L)
        val colored = NoteMetadataEdits.withAccent(original, CardAccent.SAGE)!!
        val placed = NoteMetadataEdits.withPlacement(colored, false, placement)!!
        val starred = NoteMetadataEdits.withFavorite(placed, true)
        val parts = NoteColorMetadata.split(starred.content)
        assertEquals("Title\n\nMarkdown", parts.body)
        assertEquals("sage", parts.key)
        assertEquals(1, NoteColorMetadata.placement(starred.content, false)?.slot)
        assertEquals(original.copy(content = starred.content, favorite = true, editBaseFavorite = false, syncStatus = SyncStatus.COLOR_ORDER_FAVORITE_DIRTY), starred)
    }

    @Test
    fun `unchanged operations do not queue writes`() {
        assertEquals(original, NoteMetadataEdits.withAccent(original, CardAccent.DEFAULT))
        assertEquals(original, NoteMetadataEdits.withPlacement(original, false, null))
        assertEquals(original, NoteMetadataEdits.withFavorite(original, false))
    }

    @Test
    fun `unsynced notes and local text edits remain full edits`() {
        val unsynced = original.copy(serverId = null)
        val edited = original.copy(syncStatus = SyncStatus.DIRTY)
        for (note in listOf(unsynced, edited)) {
            assertEquals(SyncStatus.DIRTY, NoteMetadataEdits.withAccent(note, CardAccent.SAGE)?.syncStatus)
            assertEquals(SyncStatus.DIRTY, NoteMetadataEdits.withFavorite(note, true).syncStatus)
        }
    }

    @Test
    fun `invalid Markdown cannot acquire a color or order comment`() {
        val invalid = original.copy(content = "<!-- ncnotes:metadata v99\n-->\n\nNote")
        assertNull(NoteMetadataEdits.withAccent(invalid, CardAccent.SAGE))
        assertNull(NoteMetadataEdits.withPlacement(invalid, false, BoardPlacement(false, 0, 124000L)))
        assertTrue(NoteMetadataEdits.withFavorite(invalid, true).favorite)
    }
}
