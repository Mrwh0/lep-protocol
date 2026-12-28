package com.localpleb.shared.escrow

import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// Transport version only. The spending tree, signatures and recovery rules are seller-last v6.
internal const val COMPACT_PRODUCT = "localpleb-escrow-init-v7"
internal const val COMPACT_DIRECT = "localpleb-escrow-direct-v7"
internal const val COMPACT_UPDATE = "localpleb-escrow-update-v7"
internal val NostrEnvelope.compactInit get() = when (tags.lastOrNull()?.firstOrNull()) {
    COMPACT_DIRECT, COMPACT_PRODUCT -> true
    else -> false
}

private fun wireName(key: String): String = when (key) {
    "PublicNonce" -> "pubnonce"
    "BuyerNonce" -> "initiator_pubnonce"
    "MediatorNonce" -> "mediator_pubnonce"
    "PartialSignature" -> "partial_sig"
    "Amount" -> "amount_sat"
    "SellerSat" -> "payout_sat"
    "FundingTxId" -> "funding_txid"
    "SettlementTxId" -> "settlement_txid"
    "TxId" -> "txid"
    "PSBT" -> "psbt"
    else -> buildString {
        key.forEachIndexed { index, c ->
            if (index > 0 && c.isUpperCase()) append('_')
            append(c.lowercaseChar())
        }
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal val compactJson = Json {
    namingStrategy = JsonNamingStrategy { _, _, name -> wireName(name) }
}

// Only map protocol field names. Never transform user text or signed listing contents.
internal fun JsonObject.compactFields() = JsonObject(mapKeys { wireName(it.key) }).also {
    require(it.size == size)
}

fun OrderRequest.encodeFields(fields: JsonObject): String =
    (if (compactWire) fields.compactFields() else fields).toString()

fun OrderRequest.fieldName(name: String): String = if (compactWire) wireName(name) else name

internal fun String.wireTerms(compact: Boolean) =
    if (compact) Json.parseToJsonElement(this).jsonObject.compactFields().toString() else this

internal fun NostrEnvelope.initField(key: String) =
    Json.parseToJsonElement(content).jsonObject[if (compactInit) wireName(key) else key]

/** One authenticated body instead of a display body plus a second full update in a tag.
 * Keep the nonce anchor, explicit actions, proof and outpoint. Recompute only deterministic
 * data from the original order and this receipt, never from the most recent chat message. */
@Serializable
private data class CompactUpdate(
    val type: String,
    val orderId: String,
    val revision: Long,
    val state: EscrowState,
    val pubnonce: String,
    val receipt: RegtestReceipt?,
    val address: String? = null,
    val amountSat: Long? = null,
    val validation: SigningValidation? = null,
    val settlementTxid: String? = null,
    val partialSig: String? = null,
    val payout: PayoutNotice? = null,
    val resolution: Resolution? = null,
    val genesis: String? = null
)

private fun OrderUpdate.compactUpdate(): CompactUpdate {
    val contract = phase == EscrowPhase.AWAITING_FUNDING
    return CompactUpdate(
        if (contract) "escrow.contract" else requireNotNull(type), quote.reference, revision,
        requireNotNull(state), requireNotNull(mediatorPubnonce), receipt,
        quote.address.takeIf { contract }, quote.amountSat.takeIf { contract }, validation,
        settlement?.txid, mediatorPartialSig, payout, resolution, genesis
    )
}

internal fun OrderUpdate.compactContent(): String = encodeUpdate(
    when (phase) {
        EscrowPhase.UNCONFIRMED, EscrowPhase.FUNDED -> requireNotNull(funding).status
        else -> messageStatus(legacy = false)
    }
)

private fun OrderUpdate.encodeUpdate(status: String): String {
    val fields = compactJson.encodeToJsonElement(compactUpdate()).jsonObject
    return buildJsonObject {
        put("type", messageType(legacy = false, structured = true))
        put("status", status)
        for ((key, value) in fields) {
            if (key == "type") continue
            put(key, if (key == "state") JsonObject(value.jsonObject - "status") else value)
        }
    }.toString()
}

private fun JsonObject.withInternalPhase(): JsonObject {
    val status = getValue("status").jsonPrimitive.content
    val phase = when (status) {
        "pending" -> EscrowPhase.AWAITING_FUNDING
        "confirmed", "ready" -> EscrowPhase.FUNDED
        else -> EscrowPhase.valueOf(status.uppercase())
    }
    val state = getValue("state").jsonObject
    require("status" !in state)
    return JsonObject(this - "status" + ("state" to JsonObject(state + ("status" to JsonPrimitive(phase.name)))))
}

internal fun OrderRequest.decodeCompactUpdate(content: String): OrderUpdate {
    val fields = compactJson.parseToJsonElement(content).jsonObject
    val historical = "status" !in fields
    val wire = compactJson.decodeFromJsonElement<CompactUpdate>(if (historical) fields else fields.withInternalPhase())
    require(wire.orderId == rumor.id && wire.revision > 0 && wire.state.roleCommands)
    require(wire.state.network == network.id)
    require(wire.genesis == network.genesis.takeUnless { network == BitcoinNetwork.REGTEST })
    val tree = requireNotNull(agentEscrow)
    val quote = RegtestQuote(rumor.id, tree.buyerKey, tree.sellerKey, tree.mediatorKey,
        tree.address, order.sats, tree.disputeBlocks)
    val plan = wire.settlementTxid?.let {
        require(wire.state.status == EscrowPhase.FUNDED && wire.validation != null)
        releaseProposal(requireNotNull(wire.receipt), wire.revision).also { plan -> require(plan.txid == it) }
    }
    val update = OrderUpdate(wire.revision, quote, wire.receipt, wire.state,
        validation = wire.validation, settlement = plan, payout = wire.payout, resolution = wire.resolution,
        mediatorPubnonce = wire.pubnonce, mediatorPartialSig = wire.partialSig, genesis = wire.genesis).withMetadata()
    // Verify historical signed bytes without ever emitting their status on a new order.
    val expected = when {
        historical -> compactJson.encodeToString(update.compactUpdate())
        fields["status"] == JsonPrimitive("ready") -> update.encodeUpdate(update.messageStatus(legacy = false))
        else -> update.compactContent()
    }
    require(expected == content)
    return update
}
