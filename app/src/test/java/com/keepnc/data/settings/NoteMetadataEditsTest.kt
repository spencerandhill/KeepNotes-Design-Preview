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
        val colored = NoteMetadataEdits.withAccent(original, CardAccent.SAGE)!!
        val starred = NoteMetadataEdits.withFavorite(colored, true)
        val parts = NoteColorMetadata.split(starred.content)
        assertEquals("Title\n\nMarkdown", parts.body)
        assertEquals("sage", parts.key)
        assertEquals(original.copy(content = starred.content, favorite = true, syncStatus = SyncStatus.COLOR_FAVORITE_DIRTY), starred)
    }

    @Test
    fun `unchanged operations do not queue writes`() {
        assertEquals(original, NoteMetadataEdits.withAccent(original, CardAccent.DEFAULT))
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
    fun `invalid Markdown cannot acquire a color comment`() {
        val invalid = original.copy(content = "<!-- ncnotes:metadata v99\n-->\n\nNote")
        assertNull(NoteMetadataEdits.withAccent(invalid, CardAccent.SAGE))
        assertTrue(NoteMetadataEdits.withFavorite(invalid, true).favorite)
    }
}
