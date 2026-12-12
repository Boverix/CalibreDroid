package net.calibredroid.local.fts

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the full-text index up to date in the background: once at start, then
 * [delayMs] after the library last changed (books added, deleted or replaced).
 */
class FullTextIndexer(
    private val index: FullTextIndex,
    private val changes: Flow<Unit>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val delayMs: Long = 3_000,
) {
    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope): Job = scope.launch {
        update()
        changes.debounce(delayMs).collect { update() }
    }

    private suspend fun update() = withContext(io) {
        try {
            index.update(isActive = { isActive })
        } catch (e: Exception) {
            // A damaged book is recorded as failed; anything else is retried at the next change.
        }
    }
}
