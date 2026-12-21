package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.XonlyPublicKey
import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.nip17.CHAT_MESSAGE

private const val ORDER_BYTES = 32
internal const val LEGACY_REQUEST = "Regtest escrow invitation. This is not an acceptance or payment."
private const val ORDER_TAG = "localpleb-order"
private const val VERSION = "regtest-v1"
private val hexId = Regex("[0-9a-f]{64}")

/** Pin these from the reviewed listing and trusted participants, never from the incoming message. */
data class RegtestInvitation(
    val listingEventId: String?,
    val buyer: String,
    val seller: String,
    val mediator: String
) {
    private val participants = listOf(buyer, seller, mediator)

    init {
        require(listingEventId == null || hexId.matches(listingEventId))
        require(participants.distinct().size == participants.size)
        participants.forEach {
            require(hexId.matches(it))
            XonlyPublicKey(it.hexToByteArray()).point()
        }
    }

    fun create(sender: String, content: String = LEGACY_REQUEST): NostrEnvelope {
        require(sender == buyer || sender == seller)
        val id = SecureRNG.nextBytes(ORDER_BYTES).toHexString()
        return EventFactory.createUnsignedEvent(sender, CHAT_MESSAGE, content, {
            tags(id).forEach { (key, value) -> raw(key, value) }
        })
    }

    // The role order is significant. Do not carry over old room tags or reply references.
    fun orderId(rumor: NostrEnvelope): String {
        require(rumor.content == LEGACY_REQUEST)
        return validateOrderTags(rumor)
    }

    fun validateOrderTags(rumor: NostrEnvelope): String {
        require(rumor.kind == CHAT_MESSAGE)
        require(rumor.pubkey == buyer || rumor.pubkey == seller)
        val id = rumor.tags.lastOrNull()?.getOrNull(1)?.substringAfter(':').orEmpty()
        require(hexId.matches(id))
        require(rumor.tags == tags(id))
        return id
    }

    private fun tags(id: String) = participants.map { listOf("p", it) } +
        listOfNotNull(listingEventId?.let { listOf("subject", it) }, listOf(ORDER_TAG, "$VERSION:$id"))
}
