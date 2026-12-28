package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.verifyHashSignatureSchnorr
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

private const val WORD_HEX = 8
private const val SIGNATURE_HEX = 128
private const val RELEASE_TYPE = "escrow.release"
private const val REFUND_ACCEPT = "escrow.refund.accept"

@Serializable
data class PayoutNotice(
    val txid: String, val confirmations: Int, val reference: String,
    val refund: Boolean = false, val mediated: Boolean = false,
    val traderProof: TraderProof? = null
)

/** Public witness data, not private recovery messages. The observer reports chain inclusion. */
@Serializable
data class TraderProof(val height: Int, val counterpartySignature: String, val initiatorSignature: String) {
    internal fun verify(order: OrderRequest, coin: RegtestReceipt, notice: PayoutNotice) {
        require(!notice.mediated && !coin.testBuyer && notice.confirmations > 0)
        require(height >= coin.height && coin.height > 0)
        if (order.asyncV6) require(height - coin.height >= V6_RECOVERY_BLOCKS)
        require(height.toLong() + notice.confirmations == coin.height.toLong() + coin.confirmations)
        val spend = order.traderSpend(coin, notice.refund)
        require(spend.txid == notice.txid)
        val contract = requireNotNull(order.agentEscrow)
        val digest = spend.sighash.hexToByteArray()
        fun checkSignature(signature: String, key: String) {
            require(signature.matches(Regex("[0-9a-f]{128}")))
            require(verifyHashSignatureSchnorr(digest, signature.hexToByteArray(), key.drop(2).hexToByteArray()))
        }
        checkSignature(counterpartySignature, contract.sellerKey)
        checkSignature(initiatorSignature, contract.buyerKey)
    }
}

internal fun OrderUpdate.putPayout(body: JsonObjectBuilder) {
    val result = payout ?: return
    body.put("SettlementTxId", result.txid)
    body.put("SettlementConfirmations", result.confirmations)
    if (result.traderProof == null) body.put("Reference", result.reference)
    else {
        body.put("Path", "traders-v5")
        body.put("SettlementBlock", result.reference)
        body.put("SettlementHeight", result.traderProof.height)
    }
    if (result.refund) body.put("Outcome", "refund")
    if (result.mediated) body.put("Path", "mediated")
}

internal fun OrderUpdate.settlementActor(order: OrderRequest) = when {
    payout?.traderProof != null -> order.mediator
    payout?.mediated == true && !payout.refund -> order.counterparty
    else -> order.initiator
}

internal fun OrderUpdate.validatePayout(order: OrderRequest) {
    if (phase !in setOf(EscrowPhase.BROADCAST, EscrowPhase.COMPLETED, EscrowPhase.REFUNDED)) {
        require(payout == null)
        return
    }
    val result = requireNotNull(payout)
    require(order.precommitted && result.reference.matches(Regex("[0-9a-f]{64}")))
    val final = if (result.refund) EscrowPhase.REFUNDED else EscrowPhase.COMPLETED
    require(result.confirmations >= 0 && phase == if (result.confirmations > 0) final else EscrowPhase.BROADCAST)
    val coin = requireNotNull(receipt)
    if (result.traderProof != null) {
        require(state?.requestedBy == order.mediator)
        return result.traderProof.verify(order, coin, result)
    }
    val expected = if (result.mediated) order.mediationPlan(coin, result.refund).txid
    else order.releaseProposal(coin, revision, result.refund).txid
    require(result.txid == expected)
}

/** For our single-input DEFAULT key path only: marker/flag, one 64-byte witness, no annex. */
internal fun ReleaseProposal.withWitness(signature: String): String {
    require(signature.length == SIGNATURE_HEX)
    return unsignedTx.take(WORD_HEX) + "0001" + unsignedTx.drop(WORD_HEX).dropLast(WORD_HEX) +
        "0140" + signature + unsignedTx.takeLast(WORD_HEX)
}

@Serializable
data class SignedRelease(
    @SerialName("Type") val type: String,
    @SerialName("OrderId") val orderId: String,
    @SerialName("Revision") val revision: Long,
    @SerialName("SessionId") val sessionId: String,
    @SerialName("Reference") val reference: String,
    @SerialName("TxId") val txid: String,
    @SerialName("SignedTx") val signedTx: String
) {
    val refund get() = type == REFUND_ACCEPT || type == CLAIM_REFUND
    val mediated get() = type == CLAIM_REFUND || type == CLAIM_PAYOUT
    fun message(order: OrderRequest) = order.groupMessage(
        if (type == CLAIM_PAYOUT) order.counterparty else order.initiator,
        (if (order.compactWire) compactJson else proposalJson).encodeToString(this)
    )

    fun verify(order: OrderRequest, rumor: NostrEnvelope, plan: ReleaseProposal, proof: SigningValidation) {
        require(order.precommitted && type in setOf(RELEASE_TYPE, REFUND_ACCEPT) && orderId == order.rumor.id)
        require(plan.destination == order.destination(refund))
        require(sessionId == order.invitationId && sessionId == proof.sessionId && reference == proof.reference)
        require(txid == plan.txid && revision == plan.revision + 1)
        val expected = message(order)
        require(rumor.kind == expected.kind && rumor.pubkey == expected.pubkey && rumor.tags == expected.tags)
        require(rumor.content == expected.content)
        val signature = signedTx.dropLast(WORD_HEX).takeLast(SIGNATURE_HEX)
        require(signedTx == plan.withWitness(signature))
        val output = requireNotNull(order.agentEscrow).outputKey
        require(verifyHashSignatureSchnorr(plan.sighash.hexToByteArray(), signature.hexToByteArray(),
            output.hexToByteArray()))
    }

    companion object {
        fun parse(text: String): SignedRelease? = runCatching {
            val body = Json.parseToJsonElement(text).jsonObject
            val codec = if ("type" in body) compactJson else Json
            codec.decodeFromJsonElement<SignedRelease>(body).also {
                require(it.type == RELEASE_TYPE || it.refund || it.mediated)
            }
        }.getOrNull()
    }
}

internal expect fun OrderRequest.aggregateRelease(
    coin: RegtestReceipt,
    plan: ReleaseProposal,
    fulfillment: SigningPacket,
    partial: String
): String

fun SigningRequest.verifiedContribution(): SigningPacket {
    require(order.precommitted && current.phase in setOf(EscrowPhase.FULFILLED, EscrowPhase.REFUND_READY))
    require(!current.acceptingRefund || order.allowsCooperativeRefund)
    require(current.state?.error == null)
    require(order.readReply(proposal) == current && current.state?.requestedBy == order.counterparty)
    val coin = requireNotNull(current.receipt)
    val plan = order.releaseProposal(coin, current.revision - 1, current.acceptingRefund)
    val source = requireNotNull(contribution)
    val signed = order.readPacket(source, plan)
    require(current.validation == SigningValidation(source.id, signed.sessionId, signed.expiresAt))
    signed.checkTime()
    signed.verifyFulfillment(order, coin, order.initialOffer(plan))
    if (order.asyncV6) SellerLastSession(order, coin).verifiedPartialSigs(signed, current)
    return signed
}

/** Explicit release only. Recheck the authenticated mediator and counterparty before burning the nonce. */
suspend fun NonceJournal.release(
    order: OrderRequest,
    approval: NostrEnvelope,
    contribution: NostrEnvelope,
    identity: PrivateKey
): SignedRelease {
    val current = order.readReply(approval)
    val fulfilled = SigningRequest(order, current, approval, contribution).verifiedContribution()
    val coin = requireNotNull(current.receipt)
    val plan = order.releaseProposal(coin, fulfilled.revision, fulfilled.refund)
    val signature = if (order.asyncV6) {
        val round = SellerLastSession(order, coin)
        val pubnonces = round.pubnonces(fulfilled)
        val partialSigs = round.verifiedPartialSigs(fulfilled, current)
        round.aggregatePartialSigs(pubnonces, listOf(round.signOnce(0, this, identity, pubnonces)) + partialSigs)
    } else {
        val partial = consume(order, coin, order.initialOffer(plan), fulfilled, identity)
        order.aggregateRelease(coin, plan, fulfilled, partial)
    }
    val type = if (fulfilled.refund) REFUND_ACCEPT else RELEASE_TYPE
    val release = SignedRelease(type, order.rumor.id, current.revision, fulfilled.sessionId,
        contribution.id, plan.txid, plan.withWitness(signature))
    release.verify(order, release.message(order), plan, requireNotNull(current.validation))
    return release
}
