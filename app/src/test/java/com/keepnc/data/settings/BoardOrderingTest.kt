package com.keepnc.data.settings

import com.keepnc.data.local.NoteEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class BoardOrderingTest {
    private fun note(id: Long, created: Long, favorite: Boolean = false) =
        NoteEntity(id = id, serverId = id + 100, content = NoteColorMetadata.create("Text", created, "android"),
            modified = created / 1000, favorite = favorite)

    private fun ids(notes: List<NoteEntity>) = BoardOrdering.sort(notes).map { it.id }

    @Test fun `favorites and other notes each sort newest creation first`() {
        val notes = listOf(note(1, 2000), note(2, 3000, true), note(3, 4000), note(4, 1000, true))
        assertEquals(listOf(2L, 4L, 3L, 1L), ids(notes))
    }

    @Test fun `editing text coloring and toggling favorites never alter the creation position`() {
        val first = note(1, 1000)
        val second = note(2, 2000)
        val third = note(3, 3000, true)
        val edited = first.copy(content = NoteColorMetadata.preserveForEdit(first.content, "Edited", 9000), modified = 9)
        val colored = edited.copy(content = NoteColorMetadata.withAccent(edited.content, CardAccent.SAGE)!!)
        assertEquals(listOf(3L, 2L, 1L), ids(listOf(colored, second, third)))
        assertEquals(listOf(3L, 1L, 2L), ids(listOf(colored.copy(favorite = true), second, third)))
        assertEquals(listOf(3L, 2L, 1L), ids(listOf(colored, second, third)))
    }

    @Test fun `use actual historical date then API creation date and unknown dates last`() {
        val historical = note(1, 1000).copy(content = NoteColorMetadata.create("Text", 1000, "web")
            .replace("created-at=1970-01-01T00:00:01.000Z", "created-at=unknown\ncreated-date=2020-03-19"))
        val raw = NoteEntity(id = 2L, content = "Raw", created = 100, modified = 99999)
        val unknown = NoteEntity(id = 3L, content = "Unknown", modified = 999999)
        val secondUnknown = unknown.copy(id = 4L, modified = 1)
        assertEquals(listOf(1L, 2L, 4L, 3L), ids(listOf(unknown, raw, historical, secondUnknown)))
    }
}
