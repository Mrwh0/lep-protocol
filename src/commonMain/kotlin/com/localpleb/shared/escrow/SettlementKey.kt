package com.localpleb.shared.escrow

import kotlinx.serialization.Serializable

private val hexId = Regex("[0-9a-f]{64}")

/** Public order derivation material, never a private key or nonce. */
@Serializable
data class SettlementKey(
    val orderId: String, val reference: String, val refund: Boolean, val mediatorFee: Boolean = false,
    val network: BitcoinNetwork = BitcoinNetwork.REGTEST
) {
    init {
        require(hexId.matches(orderId) && hexId.matches(reference))
        require(!refund || !mediatorFee)
    }
}
