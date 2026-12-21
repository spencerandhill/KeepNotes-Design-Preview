package com.keepnc.data.local

import org.junit.Assert.*
import org.junit.Test

class SyncStatusTest {
    private val color = MetadataField.COLOR
    private val favorite = MetadataField.FAVORITE

    private val persistedStates = mapOf(
        "SYNCED" to emptySet(),
        "DIRTY" to emptySet(),
        "COLOR_DIRTY" to setOf(color),
        "FAVORITE_DIRTY" to setOf(favorite),
        "COLOR_FAVORITE_DIRTY" to setOf(color, favorite),
        "PENDING_DELETE" to emptySet()
    )

    @Test
    fun `every existing database value keeps its meaning`() {
        val converters = Converters()
        assertEquals(persistedStates.keys, SyncStatus.entries.map { it.name }.toSet())
        for ((name, fields) in persistedStates) {
            val status = converters.toSyncStatus(name)
            assertEquals(name, converters.fromSyncStatus(status))
            assertEquals(fields, status.pendingFields)
            assertEquals(fields.isNotEmpty(), status.metadataDirty)
        }
    }

    @Test
    fun `all metadata transitions preserve queued fields and full edits or deletion take precedence`() {
        for (status in SyncStatus.entries) {
            for (field in MetadataField.entries) {
                val expected = when (status) {
                    SyncStatus.DIRTY, SyncStatus.PENDING_DELETE -> status
                    else -> SyncStatus.valueOf(persistedStates.entries.single {
                        it.value == persistedStates.getValue(status.name) + field
                    }.key)
                }
                assertEquals(expected, status.withMetadataChange(field))
            }
        }
    }
}
