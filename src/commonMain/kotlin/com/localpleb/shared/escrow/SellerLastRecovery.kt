package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.SecureSigner
import com.localpleb.shared.crypto.util.taggedHash
import com.localpleb.shared.crypto.verifyHashSignatureSchnorr
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private const val FORMAT = "lep-seller-last-recovery-1"
private const val MAX_PACKAGE = 131072

@Serializable
private data class Record(
    val format: String, val owner: String, val init: NostrEnvelope, val mediator: String,
    val funding: RegtestReceipt, val contract: JsonObject
) {
    fun digest() = taggedHash("LEP/SellerLastRecovery/v1", Json.encodeToString(this).encodeToByteArray())
}

@Serializable
private data class Package(val record: Record, val signature: String)

/** The exporter's attestation is local evidence, not a mediator award or a new Nostr event. */
class SellerLastRecovery private constructor(val order: OrderRequest, val receipt: RegtestReceipt) {
    companion object {
        private fun record(order: OrderRequest, receipt: RegtestReceipt, owner: String): Record {
            require(order.asyncV6 && owner in order.members && receipt.confirmations > 0 && !receipt.testBuyer)
            val tree = requireNotNull(order.agentEscrow)
            val addresses = requireNotNull(order.agentAddresses)
            val contract = buildJsonObject {
                put("network", order.network.id)
                put("genesis", order.network.genesis)
                put("orderId", order.orderId)
                if (order.customerAssigned) put("initEventId", order.initEventId)
                put("amountSat", order.order.sats)
                put("keyReference", order.keyReference)
                put("participants", Json.encodeToJsonElement(order.members))
                put("derivationRoles", Json.encodeToJsonElement(listOf("buyer", "seller", "operator")))
                put("internalKey", tree.internalKey)
                put("merkleRoot", tree.merkleRoot)
                put("scriptPubKey", tree.scriptPubKey)
                put("address", tree.address)
                put("refund", addresses.refund)
                put("payout", addresses.payout)
                put("service", Json.encodeToJsonElement(order.mediatorOutput))
                put("feePolicy", requireNotNull(order.rumor.initField("FeePolicy")))
                for (path in Fallback.entries) putJsonObject(path.name) {
                    put("delay", tree.disputeBlocks)
                    put("script", tree.script(path))
                    put("controlBlock", tree.controlBlock(path))
                }
                putJsonObject("traders") {
                    put("delay", V6_RECOVERY_BLOCKS)
                    put("script", requireNotNull(tree.cooperativeScript))
                    put("controlBlock", requireNotNull(tree.cooperativeControlBlock))
                }
            }
            return Record(FORMAT, owner, order.rumor.copy(sig = null, relayUrl = null), order.mediator, receipt, contract)
        }

        fun export(order: OrderRequest, receipt: RegtestReceipt, coin: FundingCoin, signer: SecureSigner): String {
            coin.validate(order, receipt, mediated = false)
            val record = record(order, receipt, signer.pubKeyHex)
            val signature = signer.signer(record.digest()).toHexString()
            return Json.encodeToString(Package(record, signature)).also { require(it.length <= MAX_PACKAGE) }
        }

        fun read(text: String, expectedOrder: String, owner: String): SellerLastRecovery {
            require(text.length in 1..MAX_PACKAGE)
            val (saved, signature) = Json.decodeFromString<Package>(text)
            require(saved.format == FORMAT && saved.owner == owner)
            require(signature.length == 128 && owner.length == 64)
            val order = OrderRequest.parse(saved.init, saved.mediator)
            require(order.orderId == expectedOrder)
            val rebuilt = record(order, saved.funding, owner)
            require(Json.encodeToString(Package(rebuilt, signature)) == text)
            require(verifyHashSignatureSchnorr(rebuilt.digest(), signature.hexToByteArray(), owner.hexToByteArray()))
            return SellerLastRecovery(order, saved.funding)
        }
    }

    /** Recheck the unspent output before constructing unsigned templates; never restore a signing session. */
    fun plans(coin: FundingCoin): Map<String, String> {
        coin.validate(order, receipt, mediated = false)
        val current = receipt.copy(confirmations = coin.confirmations)
        return buildMap {
            if (coin.confirmations >= requireNotNull(order.agentEscrow).disputeBlocks) {
                put("Mediated refund", order.mediationPlan(current, true).unsignedTx)
                put("Mediated payout", order.mediationPlan(current, false).unsignedTx)
            }
            if (coin.confirmations >= V6_RECOVERY_BLOCKS) {
                put("Trader refund", order.traderSpend(current, true).unsignedTx)
                put("Trader payout", order.traderSpend(current, false).unsignedTx)
            }
        }
    }
}
