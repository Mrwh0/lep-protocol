package com.localpleb.shared.nostr

import com.localpleb.shared.nostr.models.ClosedMessage
import com.localpleb.shared.nostr.models.EoseMessage
import com.localpleb.shared.nostr.models.EventMessage
import com.localpleb.shared.nostr.models.Filter
import com.localpleb.shared.nostr.models.NostrEnvelope
import io.ktor.websocket.Frame
import io.ktor.websocket.readText

const val PAGE_LIMIT = 100
private const val MAX_FRAMES = 2 * PAGE_LIMIT
private const val PAGE_BYTES = 1024 * 1024
const val EVENT_BYTES = 16 * 1024

/** Count *all* frames before decoding, even duplicates, junk and unsolicited traffic. */
internal class FrameBudget {
    private var frames = MAX_FRAMES
    private var bytes = PAGE_BYTES

    fun consume(frame: Frame): Boolean {
        bytes -= frame.data.size
        return --frames >= 0 && bytes >= 0 && frame.data.size <= EVENT_BYTES
    }
}

internal class RelayPage(private val id: String, private val filter: Filter) {
    private val budget = FrameBudget()
    private val events = linkedMapOf<String, NostrEnvelope>()
    private val limit = (filter.limit ?: PAGE_LIMIT).coerceIn(1, PAGE_LIMIT)
    private var complete = false

    fun accept(frame: Frame, relay: String): Boolean {
        if (complete || !budget.consume(frame)) return false
        var closed = false
        if (frame is Frame.Text) {
            when (val message = RelayProtocol.parse(frame.readText(), relay, id)) {
                is EventMessage -> admit(message.event)
                is EoseMessage -> complete = true
                is ClosedMessage -> closed = true
                else -> Unit
            }
        }
        return !complete && !closed
    }

    private fun admit(event: NostrEnvelope) {
        val tags = filter.t
        val matches = tags == null || event.tags.any { it.firstOrNull() == "t" && it.getOrNull(1) in tags }
        val inRange = event.createdAt in 1..(filter.until ?: Long.MAX_VALUE)
        val requested = filter.authors?.contains(event.pubkey) != false && filter.kinds?.contains(event.kind) != false
        if (matches && inRange && requested) {
            events.getOrPut(event.id) { event }
            complete = events.size >= limit
        }
    }

    fun result(): List<NostrEnvelope>? = if (complete) events.values.toList() else null
}
