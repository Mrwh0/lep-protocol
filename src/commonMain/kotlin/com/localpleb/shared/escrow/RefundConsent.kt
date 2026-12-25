package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val CONSENT = "escrow.refund.consent"
private const val CONSENT_TAG = "localpleb-refund-consent"

/** Routing only. Always verify the authenticated inner rumor against the live deposit. */
fun refundConsentOrderId(message: NostrEnvelope): String? = runCatching {
    if (message.tags.lastOrNull() != listOf(CONSENT_TAG, "1")) return null
    val body = Json.parseToJsonElement(message.content).jsonObject
    if (body["Type"]?.jsonPrimitive?.content == CONSENT) body.getValue("OrderId").jsonPrimitive.content else null
}.getOrNull()

// The transaction is knowable before CSV maturity. Only mediationPlan may authorize signing it.
private fun OrderRequest.consent(coin: RegtestReceipt, revision: Long, at: Long?): NostrEnvelope {
    require(supportsAgreedRefund && revision > 0 && coin.confirmations > 0 && !coin.testBuyer)
    val tx = buildMediation(coin, refund = true)
    val body = buildJsonObject {
        put("Type", CONSENT)
        put("OrderId", rumor.id)
        put("Revision", revision)
        put("FundingTxId", coin.txid)
        put("Vout", coin.index)
        put("FundingHeight", coin.height)
        put("Destination", destination(true))
        put("RefundSat", order.sats - tx.mining - (tx.service?.sats ?: 0))
        put("FeeSat", tx.mining)
        tx.service?.putFields(this)
        put("SettlementTxId", tx.txid)
    }
    // Pasting the JSON into ordinary chat is not consent.
    return EventFactory.createUnsignedEvent(counterparty, rumor.kind, proposalJson.encodeToString(body), {
        members.forEach { p(it) }
        e(rumor.id)
        raw("localpleb-regtest-chat", "v1")
        listing?.let { subject(it.id) }
        raw(CONSENT_TAG, "1")
    }, at)
}

fun SigningRequest.refundConsent(account: String): NostrEnvelope {
    require(refund && copy(refund = false).canRefund && account == order.counterparty)
    require(buyer == order.rumor && !order.expired())
    order.fundingPlan(current, proposal)
    return order.consent(requireNotNull(current.receipt), current.revision, null)
}

fun OrderRequest.verifyRefundConsent(coin: RegtestReceipt, revision: Long, message: NostrEnvelope) {
    require(message.pubkey == counterparty && message.sig.isNullOrEmpty())
    val expected = consent(coin, revision, message.createdAt)
    require(message.kind == expected.kind && message.tags == expected.tags &&
        message.content == expected.content && message.id == expected.id)
}

/** The seller consents via NIP-17. The initiator still has to sign the exact leaf-1 spend. */
fun OrderRequest.approveRefund(
    coin: RegtestReceipt, revision: Long, message: NostrEnvelope, operator: PrivateKey
): Resolution {
    verifyRefundConsent(coin, revision, message)
    return signResolution(coin, true, "Counterparty agreed to refund", message.id, operator, message.id)
}
