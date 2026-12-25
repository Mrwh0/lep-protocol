package com.localpleb.shared.escrow

import kotlinx.serialization.Serializable

@Serializable
data class FundingCoin(
    val network: String,
    val txid: String,
    val index: Int,
    val tip: Int,
    val confirmations: Int,
    val script: String,
    val sats: Long
) {
    fun validate(order: OrderRequest, receipt: RegtestReceipt, mediated: Boolean) {
        val contract = requireNotNull(order.agentEscrow)
        order.network.requireSigning()
        require(network == order.network.id && receipt.txid == txid && receipt.index == index)
        require(receipt.height > 0 && confirmations in 1..tip && tip - confirmations + 1 == receipt.height)
        require(confirmations >= receipt.confirmations)
        require(script == contract.scriptPubKey && sats == order.order.sats)
        require(!mediated || confirmations >= contract.disputeBlocks)
    }
}
