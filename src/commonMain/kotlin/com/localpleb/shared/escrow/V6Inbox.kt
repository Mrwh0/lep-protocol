package com.localpleb.shared.escrow

import com.localpleb.shared.nostr.NostrDataSource
import com.localpleb.shared.nostr.PAGE_LIMIT
import com.localpleb.shared.nostr.models.Filter
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.models.PublicationStatus
import com.localpleb.shared.nostr.nip17.GIFT_WRAP
import com.localpleb.shared.nostr.verify

data class V6Received(val wrap: NostrEnvelope, val rumor: NostrEnvelope)

/** Bounded rehearsal inbox. Fail closed on a full page rather than choosing a possibly stale setup. */
class V6Inbox private constructor(private val received: List<V6Received>) {
    fun select(author: String, type: String, matches: (NostrEnvelope) -> Boolean = { true }): V6Received? {
        val candidates = received.filter {
            it.rumor.pubkey == author && it.rumor.tags.lastOrNull() == listOf("lep", "regtest-v6-$type") &&
                matches(it.rumor)
        }.distinctBy { it.rumor.content }
        require(candidates.size <= 1) { "Conflicting v6 $type messages" }
        return candidates.singleOrNull()
    }

    fun nonce(plan: Preauthorization, author: String) = select(author, "nonce") {
        runCatching { plan.checkNonce(it, author) }.isSuccess
    }

    companion object {
        fun loopback(port: Int): String {
            require(port in 1..65535 && port != 7777)
            return "ws://127.0.0.1:$port"
        }

        suspend fun fetch(
            client: NostrDataSource, port: Int, terms: PreauthorizedEscrow, recipient: String,
            unwrap: (NostrEnvelope) -> NostrEnvelope?
        ): V6Inbox {
            require(recipient in terms.members)
            val filter = Filter(kinds = listOf(GIFT_WRAP), p = listOf(recipient), limit = PAGE_LIMIT)
            val page = checkNotNull(client.fetchPage(loopback(port), filter))
            check(page.size < PAGE_LIMIT) { "Private v6 inbox full; use explicit review" }
            val order = listOf("e", terms.id)
            return V6Inbox(page.mapNotNull { wrap ->
                val rumor = try { unwrap(wrap) } catch (_: IllegalArgumentException) { null }
                if (rumor == null || rumor.pubkey !in terms.members || order !in rumor.tags) null
                else V6Received(wrap, rumor)
            }.distinctBy { it.rumor.id })
        }

        suspend fun publish(client: NostrDataSource, port: Int, recipient: String, wrap: NostrEnvelope) {
            require(wrap.kind == GIFT_WRAP && wrap.tags == listOf(listOf("p", recipient)) && wrap.verify())
            val url = loopback(port)
            val result = client.publishEventToRelaysWithStatus(listOf(url), wrap).getValue(url)
            check(result.status == PublicationStatus.SUCCESS || result.status == PublicationStatus.DUPLICATE)
        }
    }
}
