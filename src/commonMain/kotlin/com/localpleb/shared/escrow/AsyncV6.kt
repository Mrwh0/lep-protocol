package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.nostr.models.NostrEnvelope

internal expect fun RegtestEscrow.beforeFunding(role: Int, seed: ByteArray): String
internal expect fun AsyncRound.signSaved(role: Int, seed: ByteArray, key: PrivateKey, nonces: List<String>): String
internal expect fun AsyncRound.signLast(key: PrivateKey, first: String, mediator: String): Pair<String, String>
internal expect fun AsyncRound.verify(role: Int, signature: String, nonces: List<String>): Boolean
internal expect fun AsyncRound.combine(nonces: List<String>, parts: List<String>): String

private fun OrderRequest.operatorBinding() =
    sha256("LocalPleb/mediator-nonce/v6:$keyReference".encodeToByteArray()).toHexString()

/** Publish only the public value, after the operator's one-use journal has committed. */
suspend fun NonceJournal.prepareMediator(order: OrderRequest): String {
    require(order.asyncV6 && !order.expired())
    val seed = SecureRNG.nextBytes(SEED_SIZE)
    try {
        val value = requireNotNull(order.agentEscrow).beforeFunding(2, seed)
        validatePublicNonce(value)
        require(value != order.rumor.initialPublicNonce())
        insert(order.operatorBinding(), seed)
        return value
    } finally {
        seed.fill(0)
    }
}

/** Key order stays initiator, counterparty, mediator regardless of when each party joins. */
internal class AsyncRound(val order: OrderRequest, val receipt: RegtestReceipt) {
    val contract = requireNotNull(order.agentEscrow)
    val keys = listOf(contract.buyerKey, contract.sellerKey, contract.mediatorKey)
    val spend = order.releaseProposal(receipt, 1)

    init {
        require(order.asyncV6 && receipt.confirmations > 0 && !receipt.testBuyer)
    }

    fun nonces(packet: SigningPacket): List<String> {
        val first = order.rumor.initialPublicNonce()
        require(packet.buyerNonce == first)
        return listOf(first, packet.publicNonce, requireNotNull(packet.mediatorNonce)).also {
            require(it.distinct().size == 3)
            it.forEach(::validatePublicNonce)
        }
    }

    suspend fun signOnce(role: Int, journal: NonceJournal, identity: PrivateKey, nonces: List<String>): String {
        val child = if (role == 2) order.mediationKey(identity) else order.cooperativeKey(identity)
        try {
            require(child.publicKey().value.toHexString() == keys[role])
            val seed = journal.take(if (role == 2) order.operatorBinding() else order.initialBinding())
            try {
                require(seed.size == SEED_SIZE && contract.beforeFunding(role, seed) == nonces[role])
                return signSaved(role, seed, child, nonces).also { check(verify(role, it, nonces)) }
            } finally {
                seed.fill(0)
            }
        } finally {
            child.value.fill(0)
        }
    }
}

/** Only after a fresh chain lookup and authenticated counterparty fulfillment. */
suspend fun NonceJournal.authorizeFulfillment(
    order: OrderRequest, receipt: RegtestReceipt, revision: Long, message: NostrEnvelope,
    expectedNonce: String, identity: PrivateKey
): String {
    require(order.asyncV6 && message.pubkey == order.counterparty)
    val plan = order.releaseProposal(receipt, revision)
    val packet = order.readPacket(message, plan)
    require(packet.mediatorNonce == expectedNonce)
    packet.checkTime()
    packet.verifySeller(order, receipt, order.initialOffer(plan))
    val round = AsyncRound(order, receipt)
    return round.signOnce(2, this, identity, round.nonces(packet))
}

internal fun AsyncRound.verifiedParts(packet: SigningPacket, update: OrderUpdate): List<String> {
    require(update.mediatorNonce == packet.mediatorNonce)
    val nonces = nonces(packet)
    val partial = requireNotNull(update.mediatorPartial)
    require(verify(2, partial, nonces))
    return listOf(requireNotNull(packet.partialSignature), partial)
}
