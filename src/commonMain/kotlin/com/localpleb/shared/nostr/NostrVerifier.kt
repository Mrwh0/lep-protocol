package com.localpleb.shared.nostr

import com.localpleb.shared.crypto.util.hexToBytes
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.crypto.verifyHashSignatureSchnorr
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.util.EventTemplate

/**
 * Verifies a Nostr event: recalculates the event ID from its content
 * (anti-tampering), then verifies the BIP-340 Schnorr signature against
 * the pubkey. `true` if both checks pass.
 */
fun NostrEnvelope.verify(): Boolean {
    if (sig.isNullOrEmpty()) return false
    return try {
        val template = EventTemplate(
            kind = this.kind,
            tags = this.tags,
            content = this.content,
            createdAt = this.createdAt
        )
        val calculatedIdBytes = sha256(template.toCanonicalJson(this.pubkey).encodeToByteArray())

        calculatedIdBytes.contentEquals(hexToBytes(id)) &&
            verifyHashSignatureSchnorr(calculatedIdBytes, hexToBytes(sig), hexToBytes(pubkey))
    } catch (_: IllegalArgumentException) {
        false
    }
}
