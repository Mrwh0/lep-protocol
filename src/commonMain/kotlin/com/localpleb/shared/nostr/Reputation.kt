package com.localpleb.shared.nostr

import com.localpleb.shared.crypto.SecureSigner
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.util.EventTemplate

const val REPUTATION_KIND = 30382
const val REPUTATION_LIFETIME = 30L * 24 * 60 * 60
private const val PERCENT = 100
private const val POLICY = "cooperation-v1"
private val publicKey = Regex("[0-9a-f]{64}")

data class Reputation(val positive: Int = 0, val negative: Int = 0) {
    val trades = positive.toLong() + negative
    val rank: Int?
        get() = when {
            trades == 0L -> null
            negative == 0 -> PERCENT
            else -> ((positive.toLong() * PERCENT + trades / 2) / trades).toInt().coerceAtMost(PERCENT - 1)
        }

    init {
        require(positive >= 0 && negative >= 0)
    }

    // A retracted last settlement replaces the old assertion with no rank, not a 0% score.
    fun sign(subject: String, createdAt: Long, issuer: SecureSigner): NostrEnvelope {
        require(publicKey.matches(subject))
        val template = EventTemplate.create(REPUTATION_KIND, "", createdAt) {
            d(subject)
            rank?.let { raw("rank", it.toString()) }
            raw("localpleb_policy", POLICY)
            raw("localpleb_positive", positive.toString())
            raw("localpleb_negative", negative.toString())
            raw("localpleb_trades", trades.toString())
        }
        return EventFactory.createSignedEvent(issuer.pubKeyHex, template, issuer.signer)
    }
}

data class Assertion(val subject: String, val score: Reputation, val event: NostrEnvelope)

private fun NostrEnvelope.readScore(): Reputation? {
    val values = tags.filter { it.size == 2 }.associate { it.first() to it.last() }
    fun count(key: String) = values[key]?.toIntOrNull()?.takeIf { it >= 0 }
    val positive = count("localpleb_positive")
    val negative = count("localpleb_negative")
    val validTags = "d" in values && values.size == tags.size
    if (positive == null || negative == null || !validTags) return null
    val score = Reputation(positive, negative)
    return score.takeIf {
        values["localpleb_policy"] == POLICY && values["localpleb_trades"] == it.trades.toString() &&
            values["rank"] == it.rank?.toString()
    }
}

/** Verify before choosing a winner: a newer forged event must not displace a valid assertion. */
fun latestAssertions(events: List<NostrEnvelope>, issuer: String, now: Long): Map<String, Assertion> =
    events.asSequence()
        .filter { it.kind == REPUTATION_KIND && it.pubkey == issuer && it.createdAt in 1..now && it.content.isEmpty() }
        .mapNotNull { event ->
            val score = event.readScore() ?: return@mapNotNull null
            val subject = event.tags.single { it.first() == "d" }.last()
            if (publicKey.matches(subject) && event.verify()) Assertion(subject, score, event) else null
        }
        .distinctBy { it.event.id }
        .sortedWith(compareByDescending<Assertion> { it.event.createdAt }.thenBy { it.event.id })
        .distinctBy { it.subject }
        .associateBy { it.subject }
