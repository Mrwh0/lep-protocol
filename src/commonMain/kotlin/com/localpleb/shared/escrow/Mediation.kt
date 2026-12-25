package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.signHashSchnorr
import com.localpleb.shared.crypto.verifyHashSignatureSchnorr
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put

const val MEDIATION_FEE = 400L
const val CLAIM_REFUND = "escrow.claim.refund"
const val CLAIM_PAYOUT = "escrow.claim.payout"
private const val WORD = 8
private const val SIG_HEX = 128
private const val WITNESS_PREFIX = "0440"
private const val SCRIPT_KEY_PREFIX = 2
private const val MAX_REASON = 500
private val signatureHex = Regex("[0-9a-f]{128}")

@Serializable
data class MediationPlan(
    val txid: String, val unsignedTx: String, val sighash: String,
    val service: MediatorOutput? = null, val mining: Long = MEDIATION_FEE
)

internal expect fun OrderRequest.buildMediation(coin: RegtestReceipt, refund: Boolean): MediationPlan

internal fun Boolean.leaf() = if (this) Fallback.BUYER_MEDIATED else Fallback.SELLER_MEDIATED

internal fun OrderRequest.mediationPlan(coin: RegtestReceipt, refund: Boolean): MediationPlan {
    require(precommitted && order.sats >= MEDIATION_FEE + P2TR_DUST)
    require(coin.height > 0 && coin.confirmations >= requireNotNull(agentEscrow).disputeBlocks)
    return buildMediation(coin, refund)
}

private fun PrivateKey.signLeaf(plan: MediationPlan) = try {
    signHashSchnorr(plan.sighash.hexToByteArray(), this).toHexString()
} finally {
    value.fill(0)
}

private fun MediationPlan.checkSignature(signature: String, key: String) {
    require(signatureHex.matches(signature))
    require(verifyHashSignatureSchnorr(sighash.hexToByteArray(), signature.hexToByteArray(),
        key.drop(SCRIPT_KEY_PREFIX).hexToByteArray()))
}

@Serializable
data class Resolution(
    val refund: Boolean,
    val reason: String,
    val review: String,
    val destination: String,
    val plan: MediationPlan,
    val signature: String,
    val consentId: String? = null
) {
    init {
        require(reason.isNotBlank() && reason.length <= MAX_REASON && reason.none { it.isISOControl() })
        require(review.matches(Regex("[0-9a-f]{64}")))
    }

    fun recipient(order: OrderRequest) = if (refund) order.initiator else order.counterparty

    internal fun commands() = EscrowPhase.RESOLVED.roleCommands().mapValues { (role, commands) ->
        if ((role == INITIATOR) == refund) commands + "/claim" else commands
    }

    fun verify(order: OrderRequest, coin: RegtestReceipt) {
        if (consentId != null) require(order.supportsAgreedRefund && refund && consentId == review)
        require(destination == order.destination(refund) && plan == order.mediationPlan(coin, refund))
        plan.checkSignature(signature, requireNotNull(order.agentEscrow).mediatorKey)
    }

    internal fun putFields(body: JsonObjectBuilder, amount: Long) {
        body.put("Outcome", if (refund) "refund" else "payout")
        body.put("Reason", reason)
        body.put("Review", review)
        consentId?.let { body.put("RefundConsent", it) }
        body.put("Destination", destination)
        body.put("InputSat", amount)
        body.put("FeeSat", plan.mining)
        plan.service?.putFields(body)
        body.put(if (refund) "RefundSat" else "PayoutSat", amount - plan.mining - (plan.service?.sats ?: 0L))
        body.put("SettlementTxId", plan.txid)
        body.put("UnsignedTx", plan.unsignedTx)
        body.put("MediatorSignature", signature)
    }

    private fun witnessPrefix() = plan.unsignedTx.take(WORD) + "0001" + plan.unsignedTx.drop(WORD).dropLast(WORD) +
        WITNESS_PREFIX + signature + "40"

    private fun signedTx(contract: RegtestEscrow, party: String): String {
        val leaf = refund.leaf()
        val script = contract.script(leaf)
        val control = contract.controlBlock(leaf)
        // Two DEFAULT signatures, leaf and control block; all four lengths fit one CompactSize byte.
        val witness = party + (script.length / 2).toByte().toHexString() +
            script + (control.length / 2).toByte().toHexString() + control
        return witnessPrefix() + witness + plan.unsignedTx.takeLast(WORD)
    }

    fun verifyClaim(order: OrderRequest, approval: NostrEnvelope, rumor: NostrEnvelope, claim: SignedRelease) {
        val current = order.readReply(approval)
        require(current.resolution == this && claim.mediated && claim.refund == refund)
        require(claim.orderId == order.rumor.id && claim.sessionId == order.invitationId && claim.txid == plan.txid)
        require(claim.reference == approval.id && claim.revision == current.revision)
        val expected = claim.message(order)
        require(rumor.pubkey == recipient(order) && rumor.kind == expected.kind && rumor.tags == expected.tags)
        require(rumor.content == expected.content)
        val contract = requireNotNull(order.agentEscrow)
        val party = claim.signedTx.drop(witnessPrefix().length).take(SIG_HEX)
        require(claim.signedTx == signedTx(contract, party))
        plan.checkSignature(party, if (refund) contract.buyerKey else contract.sellerKey)
    }

    fun claim(order: OrderRequest, approval: NostrEnvelope, identity: PrivateKey): SignedRelease {
        val current = order.readReply(approval)
        require(current.resolution == this && current.state?.error == null)
        require(identity.xOnlyPublicKey().value.toHexString() == recipient(order))
        val signature = order.cooperativeKey(identity).signLeaf(plan)
        val type = if (refund) CLAIM_REFUND else CLAIM_PAYOUT
        val claim = SignedRelease(type, order.rumor.id, current.revision, order.invitationId, approval.id,
            plan.txid, signedTx(requireNotNull(order.agentEscrow), signature))
        verifyClaim(order, approval, claim.message(order), claim)
        return claim
    }
}

/** Local human operator only. No chat text or timer calls this entry point. */
fun OrderRequest.resolveDispute(
    coin: RegtestReceipt, refund: Boolean, reason: String, review: String, operator: PrivateKey
): Resolution = signResolution(coin, refund, reason, review, operator)

internal fun OrderRequest.signResolution(
    coin: RegtestReceipt, refund: Boolean, reason: String, review: String, operator: PrivateKey,
    consentId: String? = null
): Resolution {
    val plan = mediationPlan(coin, refund)
    return Resolution(refund, reason, review, destination(refund), plan, mediationKey(operator).signLeaf(plan), consentId)
        .also { it.verify(this, coin) }
}
