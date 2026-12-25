package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.json.Json

const val SEED_SIZE = 32

/** A seed is a secret nonce equivalent. take must durably burn the entry before returning it. */
interface NonceJournal {
    suspend fun insert(binding: String, seed: ByteArray)
    suspend fun take(binding: String): ByteArray
}

suspend fun NonceJournal.retire(order: OrderRequest, account: String, now: Long) {
    require(account == order.initiator && order.expired(now))
    take(order.initialBinding()).fill(0)
}

private fun SigningPacket.binding(account: String, proposal: ReleaseProposal, network: BitcoinNetwork): String {
    val context = "LocalPleb/nonce/v1:${network.domain}:$account:${proposal.sighash}:${Json.encodeToString(this)}"
    return sha256(context.encodeToByteArray()).toHexString()
}

suspend fun NonceJournal.prepare(
    order: OrderRequest,
    current: OrderUpdate,
    message: NostrEnvelope,
    account: String
): SigningPacket {
    require(account == order.members.first() && current.phase == EscrowPhase.FUNDED)
    require(!order.precommitted && current.validation == null)
    require(current.state?.roleCommands == true && current.state.error == null)
    val plan = order.fundingPlan(current, message)
    val seed = SecureRNG.nextBytes(SEED_SIZE)
    try {
        val nonce = localNonce(order, requireNotNull(current.receipt), false, seed)
        val offer = try {
            plan.newOffer(nonce.publicNonce, order)
        } finally {
            nonce.discard()
        }
        insert(offer.binding(account, plan, order.network), seed)
        return offer
    } finally {
        seed.fill(0)
    }
}

/** Explicit approval must be checked by the caller. Never reconstruct from order data alone. */
internal suspend fun NonceJournal.consume(
    order: OrderRequest,
    receipt: RegtestReceipt,
    offer: SigningPacket,
    fulfillment: SigningPacket,
    identity: PrivateKey
): String {
    val account = identity.xOnlyPublicKey().value.toHexString()
    require(!order.asyncV6)
    require(account == order.members.first())
    val plan = order.releaseProposal(receipt, offer.revision, fulfillment.refund)
    if (order.precommitted) require(offer == order.initialOffer(plan))
    else order.readPacket(offer.message(order), plan)
    offer.checkTime()
    fulfillment.verifySeller(order, receipt, offer)
    val seed = take(if (order.precommitted) order.initialBinding() else offer.binding(account, plan, order.network))
    return try {
        offer.checkTime()
        val nonce = localNonce(order, receipt, false, seed, fulfillment.refund)
        try {
            require(nonce.publicNonce == offer.publicNonce)
            val child = order.cooperativeKey(identity)
            try {
                nonce.sign(child, offer.publicNonce, fulfillment.publicNonce)
            } finally {
                child.value.fill(0)
            }
        } finally {
            nonce.discard()
        }
    } finally {
        seed.fill(0)
    }
}
