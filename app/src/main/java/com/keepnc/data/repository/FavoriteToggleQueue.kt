package com.keepnc.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

data class PendingFavoriteChange(val target: Boolean, val committing: Boolean = false)

/**
 * The star previews the desired value immediately; the durable note/group stays unchanged during
 * the undo window. Each note has its own timer, independent of any Fragment's lifetime.
 */
internal class FavoriteToggleQueue(
    private val scope: () -> CoroutineScope,
    private val commit: suspend (Long, Boolean, () -> Boolean) -> Boolean,
    private val onSaved: () -> Unit,
    private val onFailure: (String) -> Unit
) {
    private data class Entry(val job: Job, val change: PendingFavoriteChange)

    private val lock = Any()
    // The registry is the source of truth. The StateFlow is only its immutable UI projection.
    private val entries = mutableMapOf<Long, Entry>()
    private val _pending = MutableStateFlow<Map<Long, PendingFavoriteChange>>(emptyMap())
    val pending = _pending.asStateFlow()

    fun toggle(id: Long, actual: Boolean) = synchronized(lock) {
        val existing = entries[id]
        if (existing != null) {
            // A second tap before the local transaction begins is an undo, not a second write.
            if (!existing.change.committing) cancelLocked(id)
            return@synchronized
        }

        val target = !actual
        val job = scope().launch(start = CoroutineStart.LAZY) {
            saveAfterDelay(id, target, coroutineContext.job)
        }
        entries[id] = Entry(job, PendingFavoriteChange(target))
        publishLocked()
        job.start()
        Unit
    }

    private suspend fun saveAfterDelay(id: Long, target: Boolean, job: Job) {
        try {
            delay(UNDO_WINDOW_MS)
            val saved = commit(id, target) { beginCommit(id, job) }
            if (isCurrent(id, job)) {
                if (saved) onSaved() else onFailure("Favorite change could not be saved")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (isCurrent(id, job)) onFailure(error.message ?: "Favorite change could not be saved")
        } finally {
            synchronized(lock) {
                // A cancelled timer must never remove a newer request for the same note.
                if (entries[id]?.job === job) {
                    entries.remove(id)
                    publishLocked()
                }
            }
        }
    }

    private fun isCurrent(id: Long, job: Job): Boolean = synchronized(lock) {
        entries[id]?.job === job
    }

    /** Called after obtaining the repository's sync mutex, not at the end of the timer. */
    private fun beginCommit(id: Long, job: Job): Boolean = synchronized(lock) {
        val entry = entries[id]
        if (entry == null || entry.job !== job) return@synchronized false
        entries[id] = entry.copy(change = entry.change.copy(committing = true))
        publishLocked()
        true
    }

    fun cancel(id: Long) = synchronized(lock) { cancelLocked(id) }

    fun cancelAll() = synchronized(lock) {
        val previous = entries.values.toList()
        entries.clear()
        publishLocked()
        previous.forEach { it.job.cancel() }
    }

    private fun cancelLocked(id: Long) {
        val previous = entries.remove(id)
        publishLocked()
        previous?.job?.cancel()
    }

    /** Call under lock whenever the registry changes. */
    private fun publishLocked() {
        _pending.value = entries.mapValues { it.value.change }
    }

    companion object {
        const val UNDO_WINDOW_MS = 2_000L
    }
}
