package com.localpleb.shared.escrow

import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Replay public inner rumors captured from the client. No client code, private keys or live chain. */
class RecoveryWireVectorTest {
    @Serializable
    private data class Example(
        val orderId: String, val owner: String, val network: String, val outcome: String,
        val backup: String, val coin: FundingCoin, val proposal: NostrEnvelope, val acceptance: NostrEnvelope,
        val initiator: NostrEnvelope, val counterparty: NostrEnvelope, val signedTx: String
    )

    @Test
    fun replayTwoTraderRecoveryFromSignedExports() {
        val text = checkNotNull(javaClass.getResourceAsStream("/seller-last-recovery-v6.json"))
            .bufferedReader().use { it.readText() }
        val cases = Json.parseToJsonElement(text).jsonObject.getValue("cases").jsonArray
            .map { Json.decodeFromJsonElement<Example>(it) }
        assertEquals(listOf("regtest/refund", "testnet3/payout"), cases.map { "${it.network}/${it.outcome}" })
        for (example in cases) example.replay()
    }

    private fun Example.replay() {
        val (order, receipt) = SellerLastRecovery.read(backup, orderId, owner).let { it.order to it.receipt }
        assertEquals(network, order.network.id)
        assertEquals(order.initiator, owner)
        assertTrue(order.asyncV6 && order.expired(proposal.createdAt))
        val session = Json.parseToJsonElement(proposal.content).jsonObject.getValue("SessionId").jsonPrimitive.content
        assertTrue(session.matches(Regex("[0-9a-f]{64}")))
        assertNotEquals(order.invitationId, session)
        val expires = proposal.createdAt + 3600
        assertTrue(acceptance.createdAt in proposal.createdAt until expires)
        val fallback = TraderFallback(order, receipt, outcome == "refund", coin, acceptance.id)
        val terms = buildJsonObject {
            put("Type", "escrow.recovery.propose")
            put("Network", network)
            put("OrderId", orderId)
            put("SessionId", session)
            put("ExpiresAt", expires)
            put("Outcome", outcome)
            put("FundingTxId", receipt.txid)
            put("Vout", receipt.index)
            put("Height", receipt.height)
            put("InputSat", coin.sats)
            put("FeeSat", fallback.fees.mining)
            fallback.fees.service?.let {
                put("MediatorFeeSat", it.sats)
                put("MediatorAddress", it.address)
            }
            put("OutputSat", fallback.fees.net)
            put("Destination", fallback.destination)
            put("SettlementTxId", fallback.spend.txid)
            put("Sighash", fallback.spend.sighash)
        }
        val consent = buildJsonObject {
            put("Type", "escrow.recovery.accept")
            put("OrderId", orderId)
            put("SessionId", session)
            put("Reference", proposal.id)
        }
        fun message(author: String, body: String, at: Long) = EventFactory.createUnsignedEvent(author, 14, body, {
            p(order.initiator)
            p(order.counterparty)
            e(orderId)
            raw("localpleb-recovery", "v1")
        }, at)
        assertEquals(proposal, message(order.initiator, terms.toString(), proposal.createdAt))
        assertEquals(acceptance, message(order.counterparty, consent.toString(), acceptance.createdAt))
        for (rumor in listOf(initiator, counterparty)) {
            assertTrue(rumor.createdAt in acceptance.createdAt until expires)
            fallback.verify(coin, rumor)
        }
        assertEquals(signedTx, fallback.assemble(coin, initiator, counterparty))

        // A valid Bitcoin signature does not authenticate the agreement or make the coin mature.
        val wrongReference = TraderFallback(order, receipt, fallback.refund, coin, proposal.id)
        assertFails { wrongReference.verify(coin, initiator) }
        assertFails { fallback.assemble(coin, counterparty, initiator) }
        val immature = coin.copy(tip = receipt.height + 1006, confirmations = 1007)
        assertFails { fallback.assemble(immature, initiator, counterparty) }
    }
}
