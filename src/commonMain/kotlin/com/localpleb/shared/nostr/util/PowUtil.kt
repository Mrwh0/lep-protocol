package com.localpleb.shared.nostr.util

import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.crypto.util.toHex
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object PowUtil {
    private const val BITS_PER_HEX_DIGIT = 4

    /**
     * Mines a NIP-13 proof-of-work nonce for [event] in parallel until the
     * difficulty (leading zero bits in the event ID) is met.
     *
     * @return the event updated with a "nonce" tag, recalculated id, and sig=null
     *         (the signature must be redone after mining).
     */
    suspend fun minePow(
        event: NostrEnvelope,
        difficulty: Int,
        numCores: Int = 4
    ): NostrEnvelope = withContext(Dispatchers.Default) {
        val result = CompletableDeferred<NostrEnvelope>()
        val jobs = mutableListOf<Job>()

        repeat(numCores) {
            jobs += launch {
                var counter = SecureRNG.nextLong()
                while (isActive) {
                    val newEvent = createEventWithNonce(event, counter, difficulty)
                    if (checkDifficulty(newEvent.id, difficulty)) {
                        if (result.complete(newEvent)) {
                            jobs.forEach { it.cancel() }
                        }
                    }
                    counter++
                }
            }
        }

        result.await()
    }

    private fun createEventWithNonce(
        baseEvent: NostrEnvelope,
        nonce: Long,
        difficulty: Int
    ): NostrEnvelope {
        val tags = baseEvent.tags.filter { it.firstOrNull() != "nonce" } +
            listOf(listOf("nonce", nonce.toString(), difficulty.toString()))
        val canonical = EventTemplate(
            kind = baseEvent.kind,
            tags = tags,
            content = baseEvent.content,
            createdAt = baseEvent.createdAt
        ).toCanonicalJson(baseEvent.pubkey)
        return baseEvent.copy(
            id = sha256(canonical.encodeToByteArray()).toHex(),
            tags = tags,
            sig = null
        )
    }

    private fun checkDifficulty(id: String, difficulty: Int): Boolean {
        var leadingZeros = 0
        for (c in id) {
            if (c == '0') {
                leadingZeros += BITS_PER_HEX_DIGIT
            } else {
                leadingZeros += when (c) {
                    '1' -> BITS_PER_HEX_DIGIT - 1
                    '2', '3' -> 2
                    '4', '5', '6', '7' -> 1
                    else -> 0
                }
                break
            }
        }
        return leadingZeros >= difficulty
    }
}
