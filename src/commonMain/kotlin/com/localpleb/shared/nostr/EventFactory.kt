package com.localpleb.shared.nostr

import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.crypto.util.toHex
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.util.EventTemplate
import com.localpleb.shared.nostr.util.Tags
import kotlin.time.Clock

/**
 * Creates Nostr events; decouples event construction from signing.
 * Signing is injected as a lambda so private keys stay in the crypto layer
 * (use `SecureSigner.signer` or `signHashSchnorr`).
 */
object EventFactory {

    fun createSignedEvent(
        pubkeyHex: String,
        kind: Int,
        content: String,
        tagsBuilder: (Tags.() -> Unit)? = null,
        signer: (ByteArray) -> ByteArray
    ): NostrEnvelope = createSignedEvent(
        pubkeyHex,
        EventTemplate.create(kind, content, Clock.System.now().epochSeconds, tagsBuilder ?: {}),
        signer
    )

    fun createSignedEvent(
        pubkeyHex: String,
        template: EventTemplate,
        signer: (ByteArray) -> ByteArray
    ): NostrEnvelope = template.toEnvelope(pubkeyHex, signer)

    fun createUnsignedEvent(
        pubkeyHex: String,
        kind: Int,
        content: String,
        tagsBuilder: (Tags.() -> Unit)? = null,
        createdAt: Long? = null
    ): NostrEnvelope {
        val template = EventTemplate.create(
            kind = kind,
            content = content,
            createdAt = createdAt ?: Clock.System.now().epochSeconds,
            tagsBuilder = tagsBuilder ?: {}
        )
        return template.toEnvelope(pubkeyHex)
    }

    private fun EventTemplate.toEnvelope(
        pubkeyHex: String,
        signer: ((ByteArray) -> ByteArray)? = null
    ): NostrEnvelope {
        val eventId = sha256(toCanonicalJson(pubkeyHex).encodeToByteArray())
        return NostrEnvelope(
            id = eventId.toHex(),
            pubkey = pubkeyHex,
            createdAt = createdAt,
            kind = kind,
            tags = tags,
            content = content,
            sig = signer?.invoke(eventId)?.toHex().orEmpty()
        )
    }
}
