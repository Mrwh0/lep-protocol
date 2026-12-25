package com.localpleb.shared.nostr

import com.localpleb.shared.nostr.models.AuthMessage
import com.localpleb.shared.nostr.models.ClosedMessage
import com.localpleb.shared.nostr.models.EoseMessage
import com.localpleb.shared.nostr.models.EventMessage
import com.localpleb.shared.nostr.models.Filter
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.models.NoticeMessage
import com.localpleb.shared.nostr.models.OkMessage
import com.localpleb.shared.nostr.models.PublicationResult
import com.localpleb.shared.nostr.models.PublicationStatus
import com.localpleb.shared.nostr.models.RelayMessage
import com.localpleb.shared.nostr.nip17.GIFT_WRAP
import com.localpleb.shared.crypto.SecureSigner
import io.github.aakira.napier.Napier
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSocketException
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.FrameTooBigException
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/** One window per collection, shared by all of its relay workers. */
internal class SeenEventIds(private val capacity: Int = Int.MAX_VALUE) {
    private val ids = linkedSetOf<String>()
    private val mutex = Mutex()

    suspend fun admit(id: String): Boolean = mutex.withLock {
        val added = ids.add(id)
        if (ids.size > capacity) ids.remove(ids.first())
        added
    }
}

/** Ktor client preconfigured for nostr relay websockets. */
fun defaultNostrHttpClient(): HttpClient = HttpClient {
    // JS rejects custom maxFrameSize. FrameBudget limits input before JSON decoding.
    install(WebSockets)
}

/**
 * Relay data source: subscriptions, EOSE-bounded fetches and event publishing
 * over nostr websocket relays. Ported from the original NostrDataSource with
 * fixes: Dispatchers.Default (wasmJs), bounded dedup, real NoticeMessage,
 * and relays that answer CLOSED auth-required are not retried forever.
 */
class NostrDataSource(
    private val client: HttpClient,
    private val inboxSigner: (relay: String, recipient: String) -> SecureSigner? = { _, _ -> null }
) {

    suspend fun fetchPage(relay: String, filter: Filter): List<NostrEnvelope>? {
        val id = "page-${Clock.System.now().epochSeconds}"
        val page = RelayPage(id, filter)
        withTimeoutOrNull(PAGE_TIMEOUT_MS) {
            withRelay(relay) {
                send(RelayProtocol.request(id, listOf(filter)))
                for (frame in incoming) {
                    if (!page.accept(frame, relay)) break
                }
                send("""["CLOSE","$id"]""")
            }
        }
        return page.result()
    }

    fun subscribeToEvents(
        relayUrls: List<String>,
        filters: List<Filter>
    ): Flow<RelayMessage> = channelFlow {
        val seen = SeenEventIds(MAX_SEEN_IDS)
        relayUrls.forEach { relay ->
            launch(Dispatchers.Default) { subscribe(relay, filters, seen) }
        }
    }

    private suspend fun ProducerScope<RelayMessage>.subscribe(
        relay: String,
        filters: List<Filter>,
        seen: SeenEventIds
    ) {
        var attempt = 0
        var stopped = false
        while (currentCoroutineContext().isActive && !stopped) {
            withRelay(relay) {
                var id = "sub-${Clock.System.now().epochSeconds}-${relay.hashCode()}"
                var attempted = false
                send(RelayProtocol.request(id, filters))
                attempt = 0
                val budget = if (filters.singleOrNull()?.since != null) FrameBudget() else null
                val authorScoped = filters.isNotEmpty() && filters.all { it.authors != null }
                for (frame in incoming) {
                    // A burst ends this socket, not the subscription. Retry after the delay below.
                    if (budget?.consume(frame) == false) return@withRelay
                    val message = frame.subscriptionMessage(relay, id, authorScoped)
                    if (message is AuthMessage && !attempted) {
                        attempted = true
                        val recipient = filters.singleOrNull()?.takeIf { it.kinds == listOf(GIFT_WRAP) }
                            ?.p?.singleOrNull()
                        val signer = recipient?.let { inboxSigner(relay, it) }
                        if (signer != null && signer.pubKeyHex == recipient) {
                            if (!authenticate(message, signer)) {
                                this@subscribe.send(ClosedMessage(relay, id, "auth-required: authentication failed"))
                                stopped = true
                                return@withRelay
                            }
                            // Old CLOSED / EOSE frames must not complete the authenticated replay.
                            send("""["CLOSE","$id"]""")
                            id += "-authenticated"
                            send(RelayProtocol.request(id, filters))
                            continue
                        }
                    }
                    if (message != null && (message !is EventMessage || seen.admit(message.event.id))) {
                        this@subscribe.send(message)
                    }
                    if (message is ClosedMessage && message.message.startsWith("auth-required")) {
                        stopped = true
                        break
                    }
                }
            }
            if (!stopped) {
                delay(RECONNECT_BASE_MS * (1 shl attempt.coerceAtMost(MAX_BACKOFF_SHIFT)))
                attempt++
            }
        }
    }

    private suspend fun WebSocketSession.authenticate(challenge: AuthMessage, signer: SecureSigner): Boolean {
        if (challenge.challenge.isBlank() || challenge.challenge.length > 1024) return false
        val auth = try {
            EventFactory.createSignedEvent(signer.pubKeyHex, 22242, "", {
                raw("relay", challenge.relayUrl)
                raw("challenge", challenge.challenge)
            }, signer.signer)
        } catch (_: IllegalStateException) {
            return false
        }
        return withTimeoutOrNull(PAGE_TIMEOUT_MS) {
            send("""["AUTH",${Json.encodeToString(auth)}]""")
            for (frame in incoming) {
                val reply = frame.message(challenge.relayUrl)
                if (reply is OkMessage && reply.eventId == auth.id) return@withTimeoutOrNull reply.saved
            }
            false
        } == true
    }

    fun fetchEventsTillEose(
        relayUrls: List<String>,
        filters: List<Filter>,
        timeoutMs: Long = 10000,
        frameTimeoutMs: Long? = 5000
    ): Flow<NostrEnvelope> = channelFlow {
        val seen = SeenEventIds()
        relayUrls.forEach { relay ->
            launch(Dispatchers.Default) {
                withTimeoutOrNull(minOf(timeoutMs, MAX_FETCH_MS)) {
                    withRelay(relay) {
                        val id = "sub-${Clock.System.now().epochSeconds}"
                        send(RelayProtocol.request(id, filters))
                        readUntilEose(relay, frameTimeoutMs) { event ->
                            if (seen.admit(event.id)) this@channelFlow.send(event)
                        }
                        send("""["CLOSE","$id"]""")
                    }
                }
            }
        }
    }

    private suspend fun WebSocketSession.readUntilEose(
        relay: String,
        frameTimeoutMs: Long?,
        onEvent: suspend (NostrEnvelope) -> Unit
    ) {
        var frame = receiveFrame(frameTimeoutMs)
        while (frame != null) {
            when (val message = frame.message(relay)) {
                is EventMessage -> onEvent(message.event)
                is EoseMessage -> break
                else -> Unit
            }
            frame = receiveFrame(frameTimeoutMs)
        }
    }

    suspend fun publishEventToRelays(
        relayUrls: List<String>,
        event: NostrEnvelope,
        timeoutMs: Long = 8000
    ): Map<String, Boolean> =
        publishEventToRelaysWithStatus(relayUrls, event, timeoutMs)
            .mapValues { (_, r) -> r.status == PublicationStatus.SUCCESS }

    suspend fun publishEventToRelaysWithStatus(
        relayUrls: List<String>,
        event: NostrEnvelope,
        timeoutMs: Long = 8000
    ): Map<String, PublicationResult> {
        val payload = RelayProtocol.publish(event)
        return relayUrls.associateWith { relay ->
            withTimeoutOrNull(timeoutMs) { publish(relay, event.id, payload) }
                ?: PublicationResult(PublicationStatus.FAILED, "relay timed out")
        }
    }

    private suspend fun publish(relay: String, eventId: String, payload: String): PublicationResult {
        var result = PublicationResult(PublicationStatus.FAILED, "no response from relay")
        val failure = withRelay(relay) {
            send(payload)
            for (frame in incoming) {
                when (val message = frame.message(relay)) {
                    is OkMessage -> if (message.eventId == eventId) {
                        result = message.result()
                        return@withRelay
                    }
                    is NoticeMessage -> result = PublicationResult(PublicationStatus.NOTICE, message.message)
                    is AuthMessage -> {
                        result = PublicationResult(PublicationStatus.AUTH_REQUIRED, message.challenge)
                        return@withRelay
                    }
                    else -> Unit
                }
            }
        }
        return failure?.let { PublicationResult(PublicationStatus.FAILED, it.message) } ?: result
    }

    // Ktor closes the session when the block exits, including on collector cancellation.
    private suspend fun withRelay(relay: String, block: suspend WebSocketSession.() -> Unit): Exception? {
        val failure = try {
            client.webSocket(urlString = relay) { block() }
            null
        } catch (e: WebSocketException) {
            e
        } catch (e: FrameTooBigException) {
            e
        } catch (e: IOException) {
            e
        } catch (e: ClosedSendChannelException) {
            e
        } catch (e: IllegalArgumentException) {
            e
        }
        if (failure != null) Napier.e(throwable = failure, tag = "LocalPlebRelay") { "Relay connection failed: $relay" }
        return failure
    }

    fun close() {
        client.close()
    }

    companion object {
        private const val PAGE_TIMEOUT_MS = 6000L
        private const val MAX_FETCH_MS = 15000L
        private const val MAX_BACKOFF_SHIFT = 4
        private const val MAX_SEEN_IDS = 8192
        private const val RECONNECT_BASE_MS = 5000L
    }
}

private fun Frame.subscriptionMessage(relay: String, id: String, authorScoped: Boolean): RelayMessage? =
    if (authorScoped && data.size > EVENT_BYTES) null else message(relay, id)

private suspend fun WebSocketSession.receiveFrame(timeoutMs: Long?): Frame? =
    if (timeoutMs == null) incoming.receiveCatching().getOrNull()
    else withTimeoutOrNull(timeoutMs) { incoming.receiveCatching().getOrNull() }

private fun Frame.message(relay: String, id: String? = null): RelayMessage? =
    if (this is Frame.Text) RelayProtocol.parse(readText(), relay, id) else null
