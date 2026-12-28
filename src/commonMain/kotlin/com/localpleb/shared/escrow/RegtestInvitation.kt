package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.XonlyPublicKey
import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.nip17.CHAT_MESSAGE
import com.localpleb.shared.nostr.util.Tags

private const val ORDER_BYTES = 32
internal const val LEGACY_REQUEST = "Regtest escrow invitation. This is not an acceptance or payment."
internal const val ORDER_TAG = "localpleb-order"
private const val VERSION = "regtest-v1"
internal const val ORDER_PREFIX_V2 = "v2:"
private val hexId = Regex("[0-9a-f]{64}")

fun newOrderId(): String = SecureRNG.nextBytes(ORDER_BYTES).toHexString()

/** Routing hint only. The canonical request and reply must still be authenticated. */
val NostrEnvelope.customerOrderId: String?
    get() = tags.singleOrNull { it.firstOrNull() == ORDER_TAG }?.getOrNull(1)
        ?.takeIf { it.startsWith(ORDER_PREFIX_V2) }?.removePrefix(ORDER_PREFIX_V2)?.takeIf(hexId::matches)

/** A Nostr e tag always names an event, never an arbitrary customer identifier. */
fun Tags.orderReference(order: OrderRequest) {
    e(order.initEventId)
    if (order.customerAssigned) raw(ORDER_TAG, ORDER_PREFIX_V2 + order.orderId)
}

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

    fun create(sender: String, content: String = LEGACY_REQUEST, orderId: String = newOrderId()): NostrEnvelope {
        require(sender == buyer || sender == seller)
        require(hexId.matches(orderId))
        return EventFactory.createUnsignedEvent(sender, CHAT_MESSAGE, content, {
            tags(orderId).forEach { (key, value) -> raw(key, value) }
        })
    }

    // The role order is significant. Do not carry over old room tags or reply references.
    fun orderId(rumor: NostrEnvelope): String {
        require(rumor.content == LEGACY_REQUEST)
        return validateOrderTags(rumor)
    }

    fun validateOrderTags(rumor: NostrEnvelope, compact: Boolean = false): String {
        require(rumor.kind == CHAT_MESSAGE)
        require(rumor.pubkey == buyer || rumor.pubkey == seller)
        val id = rumor.tags.lastOrNull()?.getOrNull(1)?.substringAfter(':').orEmpty()
        require(hexId.matches(id))
        require(rumor.tags == tags(id, compact && rumor.customerOrderId != null))
        return id
    }

    private fun tags(id: String, customerAssigned: Boolean = false) = participants.map { listOf("p", it) } +
        listOfNotNull(listingEventId?.let { listOf("subject", it) },
            listOf(ORDER_TAG, if (customerAssigned) ORDER_PREFIX_V2 + id else "$VERSION:$id"))
}
