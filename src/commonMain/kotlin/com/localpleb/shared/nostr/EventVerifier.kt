package com.localpleb.shared.nostr

import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val MAX_VERDICTS = 8192
private const val MAX_PARALLEL_CHECKS = 2
private val verificationDispatcher = Dispatchers.Default.limitedParallelism(MAX_PARALLEL_CHECKS)

/**
 * Lazy per-event signature verification for the view layer.
 *
 * Access the cache on the ViewModel's main thread. Workers only update their
 * own flow, so a completion after clear or eviction cannot repopulate the cache.
 * Callers must keep one retained event per ID for the cache lifetime.
 *
 * Share a limited dispatcher so fast flings cannot occupy every CPU worker.
 */
class EventVerifier(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = verificationDispatcher
) {

    enum class Verdict { PENDING, VALID, INVALID }

    private val cache = linkedMapOf<String, StateFlow<Verdict>>()

    fun cached(id: String): Verdict? = cache[id]?.value

    fun verifyIfNew(event: NostrEnvelope): StateFlow<Verdict> {
        cache[event.id]?.let { return it }
        val result = MutableStateFlow(Verdict.PENDING)
        val verdict = result.asStateFlow()
        cache[event.id] = verdict
        if (cache.size > MAX_VERDICTS) cache.remove(cache.keys.first())
        scope.launch(dispatcher) {
            result.value = if (event.verify()) Verdict.VALID else Verdict.INVALID
        }
        return verdict
    }

    fun clear() = cache.clear()

    fun retainOnly(ids: Set<String>) {
        cache.keys.retainAll(ids)
    }
}
