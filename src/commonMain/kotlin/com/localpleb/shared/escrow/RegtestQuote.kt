package com.localpleb.shared.escrow

import kotlinx.serialization.Serializable
import qrcode.QRCode

const val DEMO_SATS = 100_000L
const val DEMO_DELAY = 144
private val identifier = Regex("[0-9a-f]{64}")
internal const val MAX_EXACT_SATS = 16_777_216L
private const val SATS_PER_BTC = 100_000_000L
private const val BTC_DECIMALS = 8

class TestOrder(val reference: String, price: Float, currency: String) {
    private val listingSats = price.toLong().takeIf {
        currency.uppercase() in setOf("SAT", "SATS") && it in 1..MAX_EXACT_SATS && it.toFloat() == price
    }
    val exampleAmount = listingSats == null
    val sats = listingSats ?: DEMO_SATS
}

@Serializable
data class RegtestQuote(
    val reference: String,
    val buyer: String,
    val seller: String,
    val mediator: String,
    val address: String,
    val amountSat: Long,
    val delayBlocks: Int
) {
    fun validate(id: String, amount: Long, expected: RegtestEscrow? = null) {
        require(reference == id && identifier.matches(id))
        require(amountSat == amount && delayBlocks == DEMO_DELAY)
        val contract = expected ?: RegtestEscrow(buyer, seller, mediator, delayBlocks)
        require(buyer == contract.buyerKey && seller == contract.sellerKey && mediator == contract.mediatorKey)
        require(contract.address == address && contract.disputeBlocks == delayBlocks)
    }

    val paymentUri: String get() {
        val fraction = (amountSat % SATS_PER_BTC).toString().padStart(BTC_DECIMALS, '0')
        return "bitcoin:$address?amount=${amountSat / SATS_PER_BTC}.$fraction"
    }

    fun qrModules(): List<List<Boolean>> = QRCode(paymentUri).rawData.map { row -> row.map { it.dark } }
}

@Serializable
data class RegtestReceipt(
    val txid: String,
    val index: Int,
    val confirmations: Int,
    val testBuyer: Boolean,
    val height: Int
) {
    init {
        require(identifier.matches(txid) && index >= 0)
        require((confirmations == 0 && height == 0) || (confirmations > 0 && height > 0))
    }
}
