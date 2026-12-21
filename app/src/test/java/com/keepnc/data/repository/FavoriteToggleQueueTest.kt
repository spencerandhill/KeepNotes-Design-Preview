package com.keepnc.data.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteToggleQueueTest {
    @Test
    fun `star previews immediately but actual favorite is unchanged for exactly two seconds`() = runTest {
        val saved = mutableListOf<Pair<Long, Boolean>>()
        var syncs = 0
        val queue = FavoriteToggleQueue(
            scope = { this },
            commit = { id, target, begin -> if (begin()) { saved.add(id to target); true } else false },
            onSaved = { syncs++ },
            onFailure = { fail(it) }
        )
        queue.toggle(1L, false)
        assertEquals(PendingFavoriteChange(true), queue.pending.value[1L])
        assertTrue(saved.isEmpty())
        advanceTimeBy(1999)
        runCurrent()
        assertTrue(saved.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(1L to true), saved)
        assertEquals(1, syncs)
        assertTrue(queue.pending.value.isEmpty())
    }

    @Test
    fun `second tap cancels both star and unstar before any write or sync`() = runTest {
        var writes = 0
        val queue = FavoriteToggleQueue(
            scope = { this },
            commit = { _, _, begin -> if (begin()) { writes++; true } else false },
            onSaved = { fail("Unexpected sync") },
            onFailure = { fail(it) }
        )
        queue.toggle(1L, false)
        queue.toggle(2L, true)
        assertEquals(false, queue.pending.value[2L]?.target)
        advanceTimeBy(1999)
        runCurrent()
        queue.toggle(1L, false)
        queue.toggle(2L, true)
        assertTrue(queue.pending.value.isEmpty())
        advanceUntilIdle()
        assertEquals(0, writes)
    }

    @Test
    fun `each note has its own timer and can be undone while waiting for sync mutex`() = runTest {
        val mutexGate = CompletableDeferred<Unit>()
        val saved = mutableListOf<Long>()
        val queue = FavoriteToggleQueue(
            scope = { this },
            commit = { id, _, begin ->
                if (id == 1L) mutexGate.await()
                if (begin()) { saved.add(id); true } else false
            },
            onSaved = {},
            onFailure = { fail(it) }
        )
        queue.toggle(1L, false)
        advanceTimeBy(500)
        queue.toggle(2L, false)
        advanceTimeBy(1500)
        runCurrent()
        assertTrue(saved.isEmpty())
        // Timer elapsed, but the first note is still waiting for the local transaction.
        queue.toggle(1L, false)
        mutexGate.complete(Unit)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(2L), saved)
        assertTrue(queue.pending.value.isEmpty())
    }

    @Test
    fun `logout cancels pending timers`() = runTest {
        val queue = FavoriteToggleQueue(
            scope = { this },
            commit = { _, _, _ -> fail("Unexpected write"); false },
            onSaved = { fail("Unexpected sync") },
            onFailure = { fail(it) }
        )
        queue.toggle(1L, false)
        queue.cancelAll()
        advanceUntilIdle()
        assertTrue(queue.pending.value.isEmpty())
    }
    @Test
    fun `cancelled timer cannot remove a new timer for the same note`() = runTest {
        val saved = mutableListOf<Long>()
        val queue = FavoriteToggleQueue(
            scope = { this },
            commit = { id, _, begin -> if (begin()) { saved.add(id); true } else false },
            onSaved = {},
            onFailure = { fail(it) }
        )
        queue.toggle(1L, false)
        advanceTimeBy(1000)
        queue.toggle(1L, false)
        queue.toggle(1L, false)
        runCurrent()
        assertEquals(PendingFavoriteChange(true), queue.pending.value[1L])
        advanceTimeBy(1999)
        runCurrent()
        assertTrue(saved.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(1L), saved)
        assertTrue(queue.pending.value.isEmpty())
    }

    @Test
    fun `commit cannot be undone and failure removes the preview`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val errors = mutableListOf<String>()
        val queue = FavoriteToggleQueue(
            scope = { this },
            commit = { _, _, begin ->
                assertTrue(begin())
                gate.await()
                false
            },
            onSaved = { fail("Unexpected sync") },
            onFailure = { errors.add(it) }
        )
        queue.toggle(1L, false)
        advanceTimeBy(2000)
        runCurrent()
        assertEquals(PendingFavoriteChange(true, committing = true), queue.pending.value[1L])
        queue.toggle(1L, false)
        assertEquals(PendingFavoriteChange(true, committing = true), queue.pending.value[1L])
        gate.complete(Unit)
        runCurrent()
        assertTrue(queue.pending.value.isEmpty())
        assertEquals(listOf("Favorite change could not be saved"), errors)
    }
}
