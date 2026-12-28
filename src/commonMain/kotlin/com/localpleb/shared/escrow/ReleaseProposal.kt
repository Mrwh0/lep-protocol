package com.localpleb.shared.escrow

import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

// One P2TR input with a default-sighash signature, one P2TR output. Regtest only.
private const val RELEASE_VBYTES = 111L
const val RELEASE_FEE = RELEASE_VBYTES * 2
const val P2TR_DUST = com.localpleb.shared.bitcoin.DEFAULT_P2TR_DUST
const val MIN_ESCROW_SATS = RELEASE_FEE + P2TR_DUST
internal val proposalJson = Json { prettyPrint = true }

@Serializable
data class ReleaseProposal(
    val orderId: String,
    val revision: Long,
    @SerialName("fundingTxId") val fundingTxid: String,
    val vout: Int,
    val inputSat: Long,
    val feeSat: Long,
    @SerialName("sellerSat") val payoutSat: Long,
    val destination: String,
    val txid: String,
    val unsignedTx: String,
    val sighash: String,
    val psbt: String,
    val service: MediatorOutput? = null
)

internal expect fun OrderRequest.buildRelease(receipt: RegtestReceipt, revision: Long, refund: Boolean): ReleaseProposal

internal fun OrderRequest.destination(refund: Boolean): String {
    val addresses = requireNotNull(agentAddresses)
    return if (refund) addresses.refund else addresses.payout
}

/** V2 derives the spend locally from a verified confirmation, never a mediator-supplied PSBT. */
fun OrderRequest.fundingPlan(current: OrderUpdate, source: NostrEnvelope): ReleaseProposal {
    if (!externalFunding && !current.signingReady) return readRelease(current, source)
    require(readReply(source) == current && current.phase == EscrowPhase.FUNDED)
    require(current.state?.signedFulfillment == true && current.state.error == null)
    return releaseProposal(requireNotNull(current.receipt), current.revision)
}

fun OrderRequest.refundPlan(current: OrderUpdate, source: NostrEnvelope): ReleaseProposal {
    require(allowsCooperativeRefund && current.signingReady && readReply(source) == current)
    require(current.state?.error == null && current.state?.roleCommands == true)
    return releaseProposal(requireNotNull(current.receipt), current.revision, refund = true)
}

fun OrderRequest.releaseProposal(receipt: RegtestReceipt, revision: Long, refund: Boolean = false): ReleaseProposal {
    require(!refund || precommitted)
    require(revision > 0 && receipt.confirmations > 0 && !order.exampleAmount && usesAgentKeys)
    require(order.sats - RELEASE_FEE >= P2TR_DUST)
    return buildRelease(receipt, revision, refund)
}

internal fun OrderRequest.groupMessage(author: String, text: String, at: Long? = null) =
    EventFactory.createUnsignedEvent(author, rumor.kind, text, {
        members.forEach { p(it) }
        orderReference(this@groupMessage)
        raw("localpleb-regtest-chat", "v1")
        listing?.let { subject(it.id) }
    }, at)

fun OrderRequest.proposalMessage(proposal: ReleaseProposal, funded: Boolean = true): NostrEnvelope {
    require(proposal.orderId == orderId)
    val body = buildJsonObject {
        put("Type", "escrow.proposal")
        put("Action", "release")
        put("Revision", proposal.revision)
        put("FundingTxId", proposal.fundingTxid)
        put("Vout", proposal.vout)
        put("InputSat", proposal.inputSat)
        put("FeeSat", proposal.feeSat)
        proposal.service?.putFields(this)
        put(if (structured) "PayoutSat" else "SellerSat", proposal.payoutSat)
        put("Destination", proposal.destination)
        put("TxId", proposal.txid)
        put("UnsignedTx", proposal.unsignedTx)
        put("PSBT", proposal.psbt)
        if (funded) {
            val role = if (structured) INITIATOR else "Buyer"
            put("Commands", Json.encodeToJsonElement(mapOf(role to listOf("/nonce"))))
        }
    }
    return groupMessage(members.last(), proposalJson.encodeToString(body))
}

/** Only for authenticated inner rumors from the trusted operator. */
fun OrderRequest.readRelease(current: OrderUpdate, message: NostrEnvelope): ReleaseProposal {
    val proposal = releaseProposal(requireNotNull(current.receipt), current.revision)
    val expected = proposalMessage(proposal, current.phase == EscrowPhase.FUNDED)
    require(message.pubkey == expected.pubkey && message.kind == expected.kind)
    require(message.tags == expected.tags && message.content == expected.content)
    require(current.phase in setOf(EscrowPhase.FUNDED, EscrowPhase.FULFILLED, EscrowPhase.RELEASE_REQUESTED))
    current.quote.validate(orderId, order.sats, requireNotNull(agentEscrow))
    requireNotNull(current.state).validate(this, current)
    return proposal
}
