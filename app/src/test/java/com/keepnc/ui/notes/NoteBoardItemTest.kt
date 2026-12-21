package com.keepnc.ui.notes

import com.keepnc.data.local.NoteEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class NoteBoardItemTest {
    private val regular = NoteEntity(id = 1L, title = "Regular")
    private val favorite = NoteEntity(id = 2L, title = "Favorite", favorite = true)
    private val regular2 = NoteEntity(id = 3L, title = "Regular 2")
    private val favorite2 = NoteEntity(id = 4L, title = "Favorite 2", favorite = true)

    @Test
    fun `mixed notes are partitioned into two ordered sections with a separation`() {
        assertEquals(
            listOf(
                NoteBoardItem.Header(NoteSection.FAVORITES),
                NoteBoardItem.Card(favorite),
                NoteBoardItem.Card(favorite2),
                NoteBoardItem.Header(NoteSection.OTHER, separated = true),
                NoteBoardItem.Card(regular),
                NoteBoardItem.Card(regular2)
            ),
            buildNoteBoardItems(listOf(regular, favorite, regular2, favorite2))
        )
    }

    @Test
    fun `only nonempty sections are displayed`() {
        assertEquals(emptyList<NoteBoardItem>(), buildNoteBoardItems(emptyList()))
        assertEquals(
            listOf(NoteBoardItem.Header(NoteSection.FAVORITES), NoteBoardItem.Card(favorite)),
            buildNoteBoardItems(listOf(favorite))
        )
        assertEquals(
            listOf(NoteBoardItem.Header(NoteSection.OTHER), NoteBoardItem.Card(regular)),
            buildNoteBoardItems(listOf(regular))
        )
    }

    @Test
    fun `changing favorite status moves card without duplicating it`() {
        val unpinned = favorite.copy(favorite = false)
        assertEquals(
            listOf(
                NoteBoardItem.Header(NoteSection.FAVORITES),
                NoteBoardItem.Card(favorite2),
                NoteBoardItem.Header(NoteSection.OTHER, separated = true),
                NoteBoardItem.Card(regular),
                NoteBoardItem.Card(unpinned)
            ),
            buildNoteBoardItems(listOf(regular, unpinned, favorite2))
        )
    }
    @Test
    fun `drag slots follow the actual section headers`() {
        val mixed = buildNoteBoardItems(listOf(regular, favorite, regular2, favorite2))
        assertEquals(listOf(null, 0, 1, null, 0, 1), mixed.indices.map { mixed.groupSlotAt(it) })
        val favoritesOnly = buildNoteBoardItems(listOf(favorite, favorite2))
        assertEquals(listOf(null, 0, 1), favoritesOnly.indices.map { favoritesOnly.groupSlotAt(it) })
        val othersOnly = buildNoteBoardItems(listOf(regular, regular2))
        assertEquals(listOf(null, 0, 1), othersOnly.indices.map { othersOnly.groupSlotAt(it) })
        assertEquals(null, mixed.groupSlotAt(-1))
        assertEquals(null, mixed.groupSlotAt(mixed.size))
    }
}
