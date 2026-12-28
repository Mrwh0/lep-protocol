package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.signHashSchnorr
import com.localpleb.shared.crypto.verifyHashSignatureSchnorr
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.nip17.CHAT_MESSAGE
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class TraderSpend(val txid: String, val unsignedTx: String, val sighash: String)

internal expect fun OrderRequest.traderSpend(receipt: RegtestReceipt, refund: Boolean): TraderSpend

/** Review locally, then explicitly authorize the exact transaction. No relay or broadcast. */
class TraderFallback(
    private val order: OrderRequest,
    private val receipt: RegtestReceipt,
    val refund: Boolean,
    observed: FundingCoin,
    private val acceptanceId: String? = null
) {
    private val contract = requireNotNull(order.agentEscrow)
    private val traders = listOf(order.initiator, order.counterparty)

    init {
        require(order.precommitted && !receipt.testBuyer && receipt.confirmations > 0)
        require(acceptanceId == null || acceptanceId.matches(Regex("[0-9a-f]{64}")))
        observed.validate(order, receipt, mediated = false)
    }

    val spend = order.traderSpend(receipt, refund)
    val fees = order.traderFees(refund)
    val destination = order.destination(refund)

    private fun message(author: String, signature: String, at: Long? = null): NostrEnvelope {
        val body = buildJsonObject {
            put("Type", "escrow.traders.v5")
            put("Network", order.network.id)
            put("OrderId", order.rumor.id)
            acceptanceId?.let { put("Reference", it) }
            put("Outcome", if (refund) "refund" else "payout")
            put("txid", spend.txid)
            put("Signature", signature)
        }
        return EventFactory.createUnsignedEvent(author, CHAT_MESSAGE, order.encodeFields(body), {
            traders.forEach { p(it) }
            e(order.rumor.id)
            raw("localpleb-traders", "v5")
        }, at)
    }

    fun sign(identity: PrivateKey, coin: FundingCoin, approved: TraderSpend, at: Long? = null): NostrEnvelope {
        require(approved == spend)
        coin.validate(order, receipt, mediated = false)
        if (order.asyncV6) require(coin.confirmations >= V6_RECOVERY_BLOCKS)
        val author = identity.xOnlyPublicKey().value.toHexString()
        require(author in traders)
        val child = order.cooperativeKey(identity)
        val signature = try {
            signHashSchnorr(spend.sighash.hexToByteArray(), child).toHexString()
        } finally {
            child.value.fill(0)
        }
        return message(author, signature, at)
    }

    /** Verify a single authenticated copy before persisting it, even when the other trader has not signed. */
    fun verify(coin: FundingCoin, rumor: NostrEnvelope) {
        coin.validate(order, receipt, mediated = false)
        val key = when (rumor.pubkey) {
            order.initiator -> contract.buyerKey
            order.counterparty -> contract.sellerKey
            else -> error("Not a trader")
        }
        signature(rumor, rumor.pubkey, key)
    }

    // Only accept authenticated kind 14 rumors; rebuild every field from local terms.
    private fun signature(rumor: NostrEnvelope, author: String, key: String): String {
        require(rumor.content.length <= 1024 && rumor.sig.isNullOrEmpty())
        val value = Json.parseToJsonElement(rumor.content).jsonObject.getValue(order.fieldName("Signature")).jsonPrimitive.content
        require(value.matches(Regex("[0-9a-f]{128}")))
        require(rumor.copy(sig = "", relayUrl = null) == message(author, value, rumor.createdAt))
        require(verifyHashSignatureSchnorr(spend.sighash.hexToByteArray(), value.hexToByteArray(),
            key.drop(2).hexToByteArray()))
        return value
    }

    fun assemble(coin: FundingCoin, initiator: NostrEnvelope, counterparty: NostrEnvelope): String {
        coin.validate(order, receipt, mediated = false)
        if (order.asyncV6) require(coin.confirmations >= V6_RECOVERY_BLOCKS)
        val first = signature(initiator, order.initiator, contract.buyerKey)
        val second = signature(counterparty, order.counterparty, contract.sellerKey)
        val script = requireNotNull(contract.cooperativeScript)
        val proof = requireNotNull(contract.cooperativeControlBlock)
        val length = if (order.asyncV6) 73 else 68
        check(script.length == length * 2 && proof.length == 130)
        val tx = spend.unsignedTx
        return tx.take(8) + "0001" + tx.drop(8).dropLast(8) +
            "0440${second}40${first}${length.toByte().toHexString()}${script}41$proof" + tx.takeLast(8)
    }
}
