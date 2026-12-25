package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.secp.PublicKey
import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Clock

const val NONCE_MESSAGE = "escrow.nonce"
const val FUND_MESSAGE = "escrow.fund"
const val SIGNED_FULFILLMENT = "escrow.fulfilled"
const val SIGNED_REFUND = "escrow.refund"
private const val SESSION_BYTES = 32
private const val POINT_HEX = 66
private const val SESSION_SECONDS = 86400L
private val noncePattern = Regex("(0[23][0-9a-f]{64}){2}")
private val hex32 = Regex("[0-9a-f]{64}")
private val roleFields = mapOf("SellerSat" to "PayoutSat", "BuyerNonce" to "InitiatorNonce")
private val legacyFields = roleFields.entries.associate { it.value to it.key }
private val refundFields = roleFields + ("SellerSat" to "RefundSat")
private val refundLegacyFields = refundFields.entries.associate { it.value to it.key }

private fun JsonObject.renamed(names: Map<String, String>) =
    JsonObject(mapKeys { (key, _) -> names[key] ?: key }).also { require(it.size == size) }

/** Detached BIP-327 contribution. PSBT is the exact unsigned packet, not a final transaction. */
@Serializable
data class SigningPacket(
    @SerialName("Type") val type: String,
    @SerialName("OrderId") val orderId: String,
    @SerialName("Revision") val revision: Long,
    @SerialName("SessionId") val sessionId: String,
    @SerialName("ExpiresAt") val expiresAt: Long,
    @SerialName("TxId") val txid: String,
    @SerialName("Destination") val destination: String,
    @SerialName("SellerSat") val sellerSat: Long,
    @SerialName("FeeSat") val feeSat: Long,
    @SerialName("PSBT") val psbt: String,
    @SerialName("PublicNonce") val publicNonce: String,
    @SerialName("BuyerNonce") val buyerNonce: String? = null,
    @SerialName("PartialSignature") val partialSignature: String? = null,
    @SerialName("Commands") val commands: Map<String, List<String>>? = null,
    @SerialName("FundingTxId") val fundingTxId: String? = null,
    @SerialName("Vout") val vout: Int? = null,
    @SerialName("InputSat") val inputSat: Long? = null,
    @SerialName("UnsignedTx") val unsignedTx: String? = null,
    @SerialName("MediatorOutput") val service: MediatorOutput? = null,
    @SerialName("MediatorNonce") val mediatorNonce: String? = null
) {
    val isOffer get() = type == NONCE_MESSAGE || type == FUND_MESSAGE
    val refund get() = type == SIGNED_REFUND

    fun message(order: OrderRequest): NostrEnvelope {
        val author = if (isOffer) order.initiator else order.counterparty
        val body = Json.encodeToJsonElement(this).jsonObject
        val wire = when {
            refund -> body.renamed(refundFields)
            order.structured -> body.renamed(roleFields)
            else -> body
        }
        return order.groupMessage(author, proposalJson.encodeToString(wire))
    }

    fun checkTime(now: Long = Clock.System.now().epochSeconds) {
        require(expiresAt > now && expiresAt <= now + SESSION_SECONDS)
    }

    fun verifySeller(order: OrderRequest, receipt: RegtestReceipt, buyer: SigningPacket) {
        require(buyer.isOffer && (type == SIGNED_FULFILLMENT || (refund && order.allowsCooperativeRefund)))
        require(destination == order.destination(refund))
        require(buyer.copy(type = type, commands = null, buyerNonce = buyer.publicNonce, publicNonce = publicNonce,
            partialSignature = partialSignature, mediatorNonce = mediatorNonce) == this)
        require(order.asyncV6 == (mediatorNonce != null))
        require(publicNonce != buyer.publicNonce && hex32.matches(requireNotNull(partialSignature)))
        if (order.asyncV6) {
            val round = AsyncRound(order, receipt)
            require(round.verify(1, partialSignature, round.nonces(this)))
        } else require(verifySellerPartial(order, receipt, this))
    }

    companion object {
        fun parse(text: String): SigningPacket? = runCatching {
            val body = Json.parseToJsonElement(text).jsonObject
            val type = body["Type"]?.jsonPrimitive?.content
            if (type in setOf(NONCE_MESSAGE, FUND_MESSAGE, SIGNED_FULFILLMENT, SIGNED_REFUND))
                Json.decodeFromJsonElement<SigningPacket>(body.renamed(
                    if (type == SIGNED_REFUND) refundLegacyFields else legacyFields))
            else null
        }.getOrNull()
    }
}

internal fun ReleaseProposal.offer(
    id: String,
    expiresAt: Long,
    publicNonce: String,
    order: OrderRequest
) = SigningPacket(
    if (order.externalFunding) FUND_MESSAGE else NONCE_MESSAGE,
    orderId, revision, id, expiresAt, txid, destination, sellerSat, feeSat, psbt, publicNonce,
    fundingTxId = fundingTxId.takeIf { order.externalFunding },
    vout = vout.takeIf { order.externalFunding },
    inputSat = inputSat.takeIf { order.externalFunding },
    unsignedTx = unsignedTx.takeIf { order.externalFunding },
    service = service
)

internal fun validatePublicNonce(nonce: String) {
    require(noncePattern.matches(nonce))
    nonce.chunked(POINT_HEX).forEach { PublicKey(it.hexToByteArray()).point() }
}

/** Call after NIP-17 author verification; never trust a PSBT, nonce or sender from JSON alone. */
fun OrderRequest.readPacket(message: NostrEnvelope, proposal: ReleaseProposal): SigningPacket {
    val packet = requireNotNull(SigningPacket.parse(message.content))
    require(asyncV6 == (packet.mediatorNonce != null))
    require(!packet.refund || allowsCooperativeRefund)
    require(proposal.destination == destination(packet.refund))
    val expected = packet.message(this)
    require(message.pubkey == expected.pubkey && message.kind == expected.kind && message.tags == expected.tags)
    require(message.content == expected.content && hex32.matches(packet.sessionId))
    validatePublicNonce(packet.publicNonce)
    if (precommitted) require(!packet.isOffer)
    val nonce = packet.buyerNonce ?: packet.publicNonce
    val offer = if (precommitted) initialOffer(proposal)
    else proposal.offer(packet.sessionId, packet.expiresAt, nonce, this)
    if (packet.isOffer) {
        // Read old authenticated offers without treating their command lists as permission.
        val historical = mapOf((if (structured) COUNTERPARTY else "Seller") to listOf("/fulfilled"))
        require(packet == offer || packet == offer.copy(commands = historical))
    }
    else require(packet == offer.copy(type = packet.type, commands = null, publicNonce = packet.publicNonce,
        buyerNonce = offer.publicNonce, partialSignature = requireNotNull(packet.partialSignature),
        mediatorNonce = packet.mediatorNonce))
    return packet
}

internal interface LocalNonce {
    val publicNonce: String
    fun sign(key: PrivateKey, buyer: String, seller: String): String
    fun discard()
}

internal expect fun localNonce(
    order: OrderRequest,
    receipt: RegtestReceipt,
    seller: Boolean,
    seed: ByteArray,
    refund: Boolean = false
): LocalNonce
internal expect fun verifySellerPartial(
    order: OrderRequest,
    receipt: RegtestReceipt,
    packet: SigningPacket
): Boolean

internal fun ReleaseProposal.newOffer(publicNonce: String, order: OrderRequest): SigningPacket {
    val id = SecureRNG.nextBytes(SESSION_BYTES).toHexString()
    return offer(id, Clock.System.now().epochSeconds + SESSION_SECONDS, publicNonce, order)
}

fun OrderRequest.signFulfillment(
    current: OrderUpdate,
    proposal: NostrEnvelope,
    buyerMessage: NostrEnvelope,
    identity: PrivateKey,
    refund: Boolean = false
): SigningPacket {
    require(current.state?.error == null)
    require(identity.xOnlyPublicKey().value.toHexString() == members[1])
    val plan = if (refund) refundPlan(current, proposal) else fundingPlan(current, proposal)
    val buyer = if (precommitted) {
        require(buyerMessage == rumor)
        initialOffer(plan)
    } else readPacket(buyerMessage, plan)
    require(buyer.isOffer)
    require(current.validation == SigningValidation(buyerMessage.id, buyer.sessionId, buyer.expiresAt))
    buyer.checkTime()
    val receipt = requireNotNull(current.receipt)
    val child = cooperativeKey(identity)
    if (asyncV6) {
        try {
            val operator = requireNotNull(current.mediatorNonce)
            val (nonce, part) = AsyncRound(this, receipt).signLast(child, buyer.publicNonce, operator)
            return buyer.copy(type = SIGNED_FULFILLMENT, commands = null,
                publicNonce = nonce, buyerNonce = buyer.publicNonce, partialSignature = part,
                mediatorNonce = operator).also { it.verifySeller(this, receipt, buyer) }
        } finally {
            child.value.fill(0)
        }
    }
    val seed = SecureRNG.nextBytes(SESSION_BYTES)
    return try {
        val nonce = localNonce(this, receipt, true, seed, refund)
        try {
            val partial = nonce.sign(child, buyer.publicNonce, nonce.publicNonce)
            buyer.copy(type = if (refund) SIGNED_REFUND else SIGNED_FULFILLMENT,
                commands = null, publicNonce = nonce.publicNonce,
                buyerNonce = buyer.publicNonce, partialSignature = partial
            ).also { it.verifySeller(this, receipt, buyer) }
        } finally {
            nonce.discard()
        }
    } finally {
        child.value.fill(0)
        seed.fill(0)
    }
}
