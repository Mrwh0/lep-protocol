package com.localpleb.shared.data.repository

import com.localpleb.shared.domain.repository.NostrRelayRepository
import com.localpleb.shared.nostr.models.Filter
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.models.PublicationStatus
import com.localpleb.shared.nostr.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

const val INBOX_LIST = 10050
const val MAX_INBOX_RELAYS = 3
private const val WRITE_INTERVAL_MS = 5_000L
private const val LOCAL_WRITE_INTERVAL_MS = 250L
val escrowWriteIntervalMs: Long get() = if (localRelayMode) LOCAL_WRITE_INTERVAL_MS else WRITE_INTERVAL_MS

/** Resolve only signed NIP-17 inboxes. Discovery relays are never an implicit delivery fallback. */
suspend fun NostrRelayRepository.discoverInbox(pubkey: String, discovery: List<String>? = null): List<String> =
    discoverInbox(pubkey, if (discovery == null) relayConfig else RelayConfig(local = false, publicUrls = discovery))

suspend fun NostrRelayRepository.discoverInbox(pubkey: String, config: RelayConfig) =
    withContext(Dispatchers.Default) {
    val filter = Filter(kinds = listOf(INBOX_LIST), authors = listOf(pubkey), limit = 1)
    val pages = config.urls.map { async { fetchPage(it, filter) } }.awaitAll().filterNotNull()
    check(pages.isNotEmpty())
    val latest = pages.flatten().distinctBy { it.id }
        .filter { it.kind == INBOX_LIST && it.pubkey == pubkey && it.verify() }
        .maxWithOrNull(compareBy<NostrEnvelope> { it.createdAt }.thenByDescending { it.id })
    val urls = latest?.tags.orEmpty().filter { it.firstOrNull() == "relay" }
        .mapNotNull { it.getOrNull(1) }.mapNotNull {
            if (config.local) it.takeIf { url -> url == LOCAL_RELAY } else remoteRelay(it)
        }.distinct().take(MAX_INBOX_RELAYS)
    check(latest == null || urls.isNotEmpty())
    urls
}

/** One queue per sender, shared across orders and retries. Stop at the first acknowledged inbox copy. */
class PacedInboxPublisher {
    private val queue = Mutex()
    private var lastAttempt: TimeSource.Monotonic.ValueTimeMark? = null

    suspend fun send(relay: NostrRelayRepository, urls: List<String>, wrap: NostrEnvelope): Boolean =
        queue.withLock {
            for (url in urls) {
                val interval = if (url == LOCAL_RELAY) escrowWriteIntervalMs else WRITE_INTERVAL_MS
                lastAttempt?.let { delay(interval - it.elapsedNow().inWholeMilliseconds) }
                val result = try {
                    relay.publishEventWithStatus(listOf(url), wrap)[url]
                } finally {
                    lastAttempt = TimeSource.Monotonic.markNow()
                }
                if (result?.status == PublicationStatus.SUCCESS || result?.status == PublicationStatus.DUPLICATE) {
                    return@withLock true
                }
            }
            false
        }
}
