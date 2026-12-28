package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.nostr.models.NostrEnvelope

internal expect fun RegtestEscrow.beforeFunding(role: Int, seed: ByteArray): String
internal expect fun SellerLastSession.signSaved(role: Int, seed: ByteArray, key: PrivateKey, pubnonces: List<String>): String
internal expect fun SellerLastSession.signLast(key: PrivateKey, initiatorPubnonce: String, mediatorPubnonce: String): Pair<String, String>
internal expect fun SellerLastSession.verifyPartialSig(role: Int, partialSig: String, pubnonces: List<String>): Boolean
internal expect fun SellerLastSession.aggregatePartialSigs(pubnonces: List<String>, partialSigs: List<String>): String

private fun OrderRequest.operatorBinding() =
    sha256("LocalPleb/mediator-nonce/v6:$keyReference".encodeToByteArray()).toHexString()

/** Publish only the public value, after the operator's one-use journal has committed. */
suspend fun NonceJournal.prepareMediator(order: OrderRequest): String {
    require(order.asyncV6 && !order.expired())
    val seed = SecureRNG.nextBytes(SEED_SIZE)
    try {
        val value = requireNotNull(order.agentEscrow).beforeFunding(2, seed)
        validatePubnonce(value)
        require(value != order.rumor.initialPubnonce())
        insert(order.operatorBinding(), seed)
        return value
    } finally {
        seed.fill(0)
    }
}

/** Key order stays initiator, counterparty, mediator regardless of when each party joins. */
internal class SellerLastSession(val order: OrderRequest, val receipt: RegtestReceipt) {
    val contract = requireNotNull(order.agentEscrow)
    val keys = listOf(contract.buyerKey, contract.sellerKey, contract.mediatorKey)
    val spend = order.releaseProposal(receipt, 1)

    init {
        require(order.asyncV6 && receipt.confirmations > 0 && !receipt.testBuyer)
    }

    fun pubnonces(packet: SigningPacket): List<String> {
        val initiatorPubnonce = order.rumor.initialPubnonce()
        require(packet.initiatorPubnonce == initiatorPubnonce)
        return listOf(initiatorPubnonce, packet.pubnonce, requireNotNull(packet.mediatorPubnonce)).also {
            require(it.distinct().size == 3)
            it.forEach(::validatePubnonce)
        }
    }

    suspend fun signOnce(role: Int, journal: NonceJournal, identity: PrivateKey, pubnonces: List<String>): String {
        val child = if (role == 2) order.mediationKey(identity) else order.cooperativeKey(identity)
        try {
            require(child.publicKey().value.toHexString() == keys[role])
            val seed = journal.take(if (role == 2) order.operatorBinding() else order.initialBinding())
            try {
                require(seed.size == SEED_SIZE && contract.beforeFunding(role, seed) == pubnonces[role])
                return signSaved(role, seed, child, pubnonces).also { check(verifyPartialSig(role, it, pubnonces)) }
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
    expectedMediatorPubnonce: String, identity: PrivateKey
): String {
    require(order.asyncV6 && message.pubkey == order.counterparty)
    val plan = order.releaseProposal(receipt, revision)
    val packet = order.readPacket(message, plan)
    require(packet.mediatorPubnonce == expectedMediatorPubnonce)
    packet.checkTime()
    packet.verifyFulfillment(order, receipt, order.initialOffer(plan))
    val round = SellerLastSession(order, receipt)
    return round.signOnce(2, this, identity, round.pubnonces(packet))
}

internal fun SellerLastSession.verifiedPartialSigs(packet: SigningPacket, update: OrderUpdate): List<String> {
    require(update.mediatorPubnonce == packet.mediatorPubnonce)
    val pubnonces = pubnonces(packet)
    val mediatorPartialSig = requireNotNull(update.mediatorPartialSig)
    require(verifyPartialSig(2, mediatorPartialSig, pubnonces))
    return listOf(requireNotNull(packet.partialSig), mediatorPartialSig)
}
