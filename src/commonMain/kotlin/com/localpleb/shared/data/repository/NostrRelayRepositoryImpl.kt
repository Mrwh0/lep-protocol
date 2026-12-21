package com.localpleb.shared.data.repository

import com.localpleb.shared.domain.repository.NostrRelayRepository
import com.localpleb.shared.nostr.NostrDataSource
import com.localpleb.shared.nostr.models.Filter
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.models.PublicationResult
import com.localpleb.shared.nostr.models.RelayMessage
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer

class NostrRelayRepositoryImpl(
    private val dataSource: NostrDataSource
) : NostrRelayRepository {
    override val publishTimeoutMs get() = relayConfig.timeoutMs

    override suspend fun fetchPage(relay: String, filter: Filter) = dataSource.fetchPage(relay, filter)

    override suspend fun subscribeToEvents(
        relayUrls: List<String>,
        filters: List<Filter>
    ): Flow<RelayMessage> =
        // Bounded: consumers that fall behind drop the oldest events instead
        // of queueing every message in unbounded heap.
        dataSource.subscribeToEvents(relayUrls, filters)
            .buffer(capacity = FLOW_BUFFER_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override suspend fun fetchEventsTillEose(
        relayUrls: List<String>,
        filters: List<Filter>,
        timeoutMs: Long,
        frameTimeoutMs: Long?
    ): Flow<NostrEnvelope> = dataSource.fetchEventsTillEose(relayUrls, filters, timeoutMs, frameTimeoutMs)

    override suspend fun publishEvent(
        relayUrls: List<String>,
        event: NostrEnvelope,
        timeoutMs: Long
    ): Map<String, Boolean> = dataSource.publishEventToRelays(relayUrls, event, timeoutMs)

    override suspend fun publishEventWithStatus(
        relayUrls: List<String>,
        event: NostrEnvelope,
        timeoutMs: Long
    ): Map<String, PublicationResult> = dataSource.publishEventToRelaysWithStatus(relayUrls, event, timeoutMs)

    override fun close() = dataSource.close()

    companion object {
        private const val FLOW_BUFFER_CAPACITY = 1024
    }
}
