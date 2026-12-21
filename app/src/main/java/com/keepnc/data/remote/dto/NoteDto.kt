package com.keepnc.data.remote.dto

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName

/**
 * Mirrors the note object returned by Nextcloud Notes API v1.
 * See: https://github.com/nextcloud/notes/blob/main/docs/api/v1.md
 *
 * [id]       — server-side note ID
 * [etag]     — used for conditional requests / conflict detection
 * [readonly] — true if the note is from a shared read-only source
 * [modified] — Unix timestamp (seconds) of last modification on the server
 * [title]    — note title (server may auto-generate from content first line)
 * [category] — string category / label; empty string means uncategorized
 * [content]  — full note body (Markdown)
 * [favorite] — pinned flag
 */
@Keep
data class NoteDto(
    @SerializedName("id") val id: Long = 0L,
    @SerializedName("etag") val etag: String? = null,
    @SerializedName("readonly") val readonly: Boolean = false,
    @SerializedName("modified") val modified: Long = 0L,
    @SerializedName("title") val title: String? = "",
    @SerializedName("category") val category: String? = "",
    @SerializedName("content") val content: String? = null,
    @SerializedName("favorite") val favorite: Boolean = false,
    @SerializedName("created") val created: Long? = null,
    @SerializedName("error") val error: Boolean = false
)

/** The index returned by GET /notes?exclude=content; never use it as note content. */
@Keep
data class NoteSummaryDto(
    @SerializedName("id") val id: Long = 0L,
    @SerializedName("etag") val etag: String? = null,
    @SerializedName("modified") val modified: Long? = null,
    @SerializedName("title") val title: String? = null,
    @SerializedName("category") val category: String? = null,
    @SerializedName("favorite") val favorite: Boolean? = null,
    @SerializedName("readonly") val readonly: Boolean = false,
    @SerializedName("created") val created: Long? = null
)

/**
 * Request body for POST /notes — create a new note.
 */
@Keep
data class NoteCreateRequest(
    @SerializedName("title") val title: String = "",
    @SerializedName("content") val content: String = "",
    @SerializedName("category") val category: String = "",
    @SerializedName("favorite") val favorite: Boolean = false,
    @SerializedName("modified") val modified: Long? = null
)

/**
 * Request body for PUT /notes/{id} — update an existing note.
 */
@Keep
data class NoteUpdateRequest(
    @SerializedName("title") val title: String = "",
    @SerializedName("content") val content: String = "",
    @SerializedName("category") val category: String = "",
    @SerializedName("favorite") val favorite: Boolean = false,
    @SerializedName("modified") val modified: Long? = null
)

/** Metadata changes preserve the server’s existing modification date and omit unrelated fields. */
@Keep
data class NoteContentUpdateRequest(
    @SerializedName("content") val content: String,
    @SerializedName("modified") val modified: Long? = null,
    @SerializedName("favorite") val favorite: Boolean? = null
)

/**
 * Response body for GET /settings — Nextcloud Notes server settings.
 */
@Keep
data class NotesSettingsDto(
    @SerializedName("notesPath") val notesPath: String? = null,
    @SerializedName("fileSuffix") val fileSuffix: String? = null,
    @SerializedName("noteMode") val noteMode: String? = null
)
