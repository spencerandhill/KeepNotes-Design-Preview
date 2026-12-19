package com.keepnc.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private val lock = Any()
    private val jobs = mutableMapOf<Long, Job>()
    private val _pending = MutableStateFlow<Map<Long, PendingFavoriteChange>>(emptyMap())
    val pending = _pending.asStateFlow()

    fun toggle(id: Long, actual: Boolean) = synchronized(lock) {
        val current = _pending.value[id]
        if (current != null) {
            // A second tap before the local transaction begins is an undo, not a second write.
            if (!current.committing) cancelLocked(id)
            return@synchronized
        }

        val target = !actual
        lateinit var job: Job
        job = scope().launch(start = CoroutineStart.LAZY) {
            try {
                delay(UNDO_WINDOW_MS)
                val saved = commit(id, target) {
                    // Called after the repository obtains its sync mutex. Until then an undo
                    // remains safe (even if a network sync is occupying the mutex).
                    synchronized(lock) {
                        if (jobs[id] !== job) false
                        else {
                            _pending.value = _pending.value + (id to PendingFavoriteChange(target, committing = true))
                            true
                        }
                    }
                }
                if (saved) {
                    if (synchronized(lock) { jobs[id] === job }) onSaved()
                } else if (synchronized(lock) { jobs[id] === job }) {
                    onFailure("Favorite change could not be saved")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (synchronized(lock) { jobs[id] === job })
                    onFailure(error.message ?: "Favorite change could not be saved")
            } finally {
                synchronized(lock) {
                    if (jobs[id] === job) {
                        jobs.remove(id)
                        _pending.value = _pending.value - id
                    }
                }
            }
        }
        jobs[id] = job
        _pending.value = _pending.value + (id to PendingFavoriteChange(target))
        job.start()
        Unit
    }

    fun cancel(id: Long) = synchronized(lock) { cancelLocked(id) }

    fun cancelAll() = synchronized(lock) {
        val previous = jobs.values.toList()
        jobs.clear()
        _pending.value = emptyMap()
        previous.forEach { it.cancel() }
    }

    private fun cancelLocked(id: Long) {
        val previous = jobs.remove(id)
        _pending.value = _pending.value - id
        previous?.cancel()
    }

    companion object {
        const val UNDO_WINDOW_MS = 2_000L
    }
}
