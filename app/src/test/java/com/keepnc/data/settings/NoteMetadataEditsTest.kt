package com.keepnc.data.settings

import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import org.junit.Assert.*
import org.junit.Test

class NoteMetadataEditsTest {
    private val original = NoteEntity(
        id = 1L, serverId = 101L, title = "Title", content = "Title\n\nMarkdown",
        category = "Category", etag = "tag", modified = 123L, syncStatus = SyncStatus.SYNCED
    )

    @Test
    fun `combined changes preserve the document date and unrelated fields`() {
        val placement = BoardPlacement(false, 1, setOf(101L, 102L))
        val colored = NoteMetadataEdits.withAccent(original, CardAccent.SAGE)!!
        val placed = NoteMetadataEdits.withPlacement(colored, false, placement)!!
        val starred = NoteMetadataEdits.withFavorite(placed, true)
        val expected = original.copy(
            content = original.content + "\n\n<!-- ncnotes:color=sage -->\n\n<!-- ncnotes:order=v1:o:1:101,102 -->",
            favorite = true, syncStatus = SyncStatus.COLOR_ORDER_FAVORITE_DIRTY
        )
        assertEquals(expected, starred)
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
        val invalid = original.copy(content = "```\nunfinished")
        assertNull(NoteMetadataEdits.withAccent(invalid, CardAccent.SAGE))
        assertNull(NoteMetadataEdits.withPlacement(invalid, false, BoardPlacement(false, 0, setOf(101L))))
        assertTrue(NoteMetadataEdits.withFavorite(invalid, true).favorite)
    }
}
