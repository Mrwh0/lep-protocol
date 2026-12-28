package com.localpleb.shared.escrow

import com.localpleb.shared.bitcoin.BitcoinNetwork
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A rejected initiation has no contract, funding address, revision or signing authority. */
enum class DeclineReason(val code: String, internal val historicalReason: String) {
    CAPACITY_REACHED("capacity_reached", "This mediator is at capacity. Try a new request later."),
    FUNDING_DIRECTION_REQUIRED("funding_direction_required", "A funder-authored listing needs an explicit funding direction.")
}

private fun OrderRequest.declineContent(reason: DeclineReason) = buildJsonObject {
    put("type", "escrow.update")
    put("order_id", rumor.id)
    put("status", "declined")
    put("reason", reason.code)
}.toString()

fun OrderRequest.decline(reason: DeclineReason): NostrEnvelope {
    require(asyncV6)
    return groupMessage(mediator, declineContent(reason))
}

/** Only for authenticated NIP-17 rumors. Match the complete canonical reply, never a text prefix. */
fun OrderRequest.readDecline(message: NostrEnvelope): DeclineReason? {
    if (!asyncV6 || message.pubkey != mediator || message.kind != rumor.kind || !message.sig.isNullOrEmpty()) return null
    val reason = DeclineReason.entries.firstOrNull {
        message.content == declineContent(it) || (network == BitcoinNetwork.REGTEST &&
            message.content == "Escrow declined. ${it.historicalReason} No contract issued. Do not pay.")
    } ?: return null
    val expected = groupMessage(mediator, message.content, message.createdAt)
    return reason.takeIf { message.tags == expected.tags && message.id == expected.id }
}
