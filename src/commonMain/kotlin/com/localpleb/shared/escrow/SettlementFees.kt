package com.localpleb.shared.escrow

import com.localpleb.shared.bitcoin.P2TR_OUTPUT_VBYTES
import com.localpleb.shared.bitcoin.taprootScript
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

private const val OUTPUT_FEE = P2TR_OUTPUT_VBYTES * 2
internal const val TREE_PRODUCT = "localpleb-escrow-init-v5"
internal const val TREE_DIRECT = "localpleb-escrow-direct-v5"
internal const val ASYNC_PRODUCT = "localpleb-escrow-init-v6"
internal const val ASYNC_DIRECT = "localpleb-escrow-direct-v6"
private const val TRADER_LEAF_MINING = 161L * 2
private const val DELAYED_TRADER_MINING = 163L * 2
private const val MEDIATED_POLICY = "payout-and-mediated-refund-1pct-p2tr-v2"

internal fun NostrEnvelope.hasMediatedPolicy() =
    Json.parseToJsonElement(content).jsonObject["FeePolicy"] == JsonPrimitive(MEDIATED_POLICY)

fun payoutServiceFee(gross: Long): Long = (gross / 100).takeIf { it >= P2TR_DUST } ?: 0L

internal fun String.withTreeTerms(gross: Long, async: Boolean = false, mediatedPolicy: Boolean = async): String {
    require(!mediatedPolicy || async)
    require(gross in directAmounts)
    val fee = payoutServiceFee(gross)
    val extra = if (fee > 0) OUTPUT_FEE else 0L
    val recoveryMining = if (async) DELAYED_TRADER_MINING else TRADER_LEAF_MINING
    val body = Json.parseToJsonElement(this).jsonObject + mapOf(
        "Tree" to JsonPrimitive(if (async) "seller-last-v6" else "traders-and-disputes-v5"),
        "FeePolicy" to JsonPrimitive(if (mediatedPolicy) MEDIATED_POLICY else "payout-1pct-p2tr-v1"),
        "MediatorFeeSat" to JsonPrimitive(fee),
        "PayoutMiningSat" to JsonPrimitive(RELEASE_FEE + extra),
        "ClaimMiningSat" to JsonPrimitive(MEDIATION_FEE + extra),
        "TraderPayoutMiningSat" to JsonPrimitive(recoveryMining + extra),
        "TraderRefundMiningSat" to JsonPrimitive(recoveryMining),
        "RefundMediatorFeeSat" to JsonPrimitive(if (mediatedPolicy) fee else 0L)
    )
    return proposalJson.encodeToString(JsonObject(if (async) body +
        ("TraderRecoveryBlocks" to JsonPrimitive(V6_RECOVERY_BLOCKS)) else body))
}

fun OrderRequest.traderFees(refund: Boolean): SettlementFees {
    require(precommitted)
    return feesForSpend(!refund, if (asyncV6) DELAYED_TRADER_MINING else TRADER_LEAF_MINING)
}

@Serializable
data class MediatorOutput(val sats: Long, val address: String) {
    internal fun putFields(body: JsonObjectBuilder) {
        body.put("MediatorFeeSat", sats)
        body.put("MediatorAddress", address)
    }
}

data class SettlementFees(val net: Long, val mining: Long, val service: MediatorOutput?)

fun OrderRequest.settlementFees(refund: Boolean, mediated: Boolean = false): SettlementFees =
    feesForSpend(!refund || (mediated && supportsAgreedRefund), if (mediated) MEDIATION_FEE else RELEASE_FEE)

private fun OrderRequest.feesForSpend(chargeService: Boolean, base: Long): SettlementFees {
    val service = if (chargeService) mediatorOutput else null
    val mining = base + if (service == null) 0 else OUTPUT_FEE
    val net = order.sats - mining - (service?.sats ?: 0)
    require(net >= P2TR_DUST)
    return SettlementFees(net, mining, service)
}

internal fun String.p2trScript(network: BitcoinNetwork = BitcoinNetwork.REGTEST): ByteArray = network.taprootScript(this)
