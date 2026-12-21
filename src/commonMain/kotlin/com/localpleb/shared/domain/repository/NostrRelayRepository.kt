package com.localpleb.shared.domain.repository

import com.localpleb.shared.nostr.models.Filter
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.models.PublicationResult
import com.localpleb.shared.nostr.models.RelayMessage
import kotlinx.coroutines.flow.Flow

fun interface RelayPageSource {
    /** Null means incomplete (for example timeout); an empty page means confirmed EOSE. */
    suspend fun fetchPage(relay: String, filter: Filter): List<NostrEnvelope>?
}

private const val DEFAULT_PUBLISH_TIMEOUT_MS = 8000L

interface NostrRelayRepository : RelayPageSource {
    val publishTimeoutMs: Long get() = DEFAULT_PUBLISH_TIMEOUT_MS
    suspend fun subscribeToEvents(relayUrls: List<String>, filters: List<Filter>): Flow<RelayMessage>
    suspend fun fetchEventsTillEose(
        relayUrls: List<String>,
        filters: List<Filter>,
        timeoutMs: Long = 10000,
        frameTimeoutMs: Long? = 5000
    ): Flow<NostrEnvelope>
    suspend fun publishEvent(
        relayUrls: List<String>,
        event: NostrEnvelope,
        timeoutMs: Long = publishTimeoutMs
    ): Map<String, Boolean>
    suspend fun publishEventWithStatus(
        relayUrls: List<String>,
        event: NostrEnvelope,
        timeoutMs: Long = publishTimeoutMs
    ): Map<String, PublicationResult>
    fun close()
}
