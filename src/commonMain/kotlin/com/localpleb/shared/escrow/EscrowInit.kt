package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.encodeNostrBech32
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.models.ProductContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal const val INIT_PRODUCT = "localpleb-escrow-init-v1"
internal const val EXTERNAL_PRODUCT = "localpleb-escrow-init-v2"
const val INITIATOR = "Initiator"
internal const val COUNTERPARTY = "Counterparty"

internal fun String.onChain(network: BitcoinNetwork): String {
    network.requireSigning()
    if (network == BitcoinNetwork.REGTEST) return this
    val fields = Json.parseToJsonElement(this).jsonObject
    return proposalJson.encodeToString(JsonObject(fields + mapOf(
        "Network" to JsonPrimitive(network.id), "Genesis" to JsonPrimitive(network.genesis))))
}

internal fun NostrEnvelope.escrowNetwork(): BitcoinNetwork {
    val id = initField("Network")
    val network = BitcoinNetwork.entries.single { id == JsonPrimitive(it.id) }
    network.requireSigning()
    if (compactInit || network != BitcoinNetwork.REGTEST) require(hasMediatedPolicy())
    if (network != BitcoinNetwork.REGTEST) require(initField("Genesis") == JsonPrimitive(network.genesis))
    return network
}

internal fun NostrEnvelope.validateInitial(body: String, session: String, network: BitcoinNetwork): String {
    val terms = body.onChain(network).wireTerms(compactInit)
    require(content == initialContent(terms, session, createdAt, initialPubnonce(), compactInit, customerOrderId != null))
    return initialKeyReference(terms, session, network)
}

// The seal identifies the funder. The signed listing can belong to either trader.
internal fun initContent(members: List<String>, listing: NostrEnvelope, product: ProductContent): String {
    val (initiator, counterparty) = members
    require(listing.pubkey == initiator || listing.pubkey == counterparty)
    product.authorFunds?.let { require(it == (listing.pubkey == initiator)) }
    val price = Json.parseToJsonElement(listing.content).jsonObject.getValue("price").jsonPrimitive.content
    val terms = TestOrder(listing.id, product.price, product.currency)
    require(!terms.exampleAmount && price.substringBefore('.').toLongOrNull() == terms.sats)
    require(price.substringAfter('.', "0").all { it == '0' })
    return initContent(members, terms.sats, product.description?.takeIf { it.isNotBlank() } ?: product.name, listing.id)
}

internal fun initContent(members: List<String>, sats: Long, description: String, listingId: String? = null): String {
    val (initiator, counterparty, mediator) = members
    return proposalJson.encodeToString(buildJsonObject {
        put("Type", "escrow.init")
        put("Protocol", "LEP-01")
        put("Network", "regtest")
        put("Asset", "BTC")
        put("Unit", "sats")
        put("Amount", sats)
        put(INITIATOR, encodeNostrBech32("npub", initiator.hexToByteArray()))
        put(COUNTERPARTY, encodeNostrBech32("npub", counterparty.hexToByteArray()))
        put("Mediator", encodeNostrBech32("npub", mediator.hexToByteArray()))
        listingId?.let { put("ListingId", it) }
        put("Description", description)
        put("DisputeBlocks", DEMO_DELAY)
    })
}
