package com.keepnc.data.repository

import com.keepnc.data.local.NoteEntity
import com.keepnc.data.settings.NoteColorMetadata
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Fingerprint of the editable text fields. V1 metadata and the native favorite
 * flag are intentionally excluded: they are reconciled independently.
 */
internal fun NoteEntity.textRevision(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in listOf(title, NoteColorMetadata.split(content).body, category)) {
        val bytes = field.toByteArray(Charsets.UTF_8)
        digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun NoteEntity.canReplaceTextOf(remote: NoteEntity): Boolean =
    textRevision() == remote.textRevision() ||
        (editBaseRevision?.let { it == remote.textRevision() }
            ?: (!etag.isNullOrBlank() && etag == remote.etag))

internal fun NoteEntity.asConflictCopy(now: Long): NoteEntity = copy(
    serverId = null,
    title = "${title.ifBlank { "Note" }} (conflict copy)",
    content = NoteColorMetadata.conflictCopy(content, now),
    created = now / 1000,
    modified = now / 1000,
    etag = null,
    syncStatus = com.keepnc.data.local.SyncStatus.DIRTY,
    editBaseRevision = null,
    editBaseFavorite = null
)
