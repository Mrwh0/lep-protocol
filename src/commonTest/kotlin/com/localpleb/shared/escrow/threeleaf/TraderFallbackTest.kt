package com.localpleb.shared.escrow.threeleaf

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.escrow.BUYER
import com.localpleb.shared.escrow.DIRECT_VERSION
import com.localpleb.shared.escrow.EscrowAction
import com.localpleb.shared.escrow.EscrowPhase
import com.localpleb.shared.escrow.EscrowState
import com.localpleb.shared.escrow.FundingCoin
import com.localpleb.shared.escrow.MEDIATOR
import com.localpleb.shared.escrow.OrderRequest
import com.localpleb.shared.escrow.OrderUpdate
import com.localpleb.shared.escrow.PayoutNotice
import com.localpleb.shared.escrow.RegtestEscrow
import com.localpleb.shared.escrow.RegtestQuote
import com.localpleb.shared.escrow.RegtestReceipt
import com.localpleb.shared.escrow.SELLER
import com.localpleb.shared.escrow.TREE_DIRECT
import com.localpleb.shared.escrow.TraderFallback
import com.localpleb.shared.escrow.TraderProof
import com.localpleb.shared.escrow.initContent
import com.localpleb.shared.escrow.initialContent
import com.localpleb.shared.escrow.mediationPlan
import com.localpleb.shared.escrow.releaseProposal
import com.localpleb.shared.escrow.withTreeTerms
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.nip17.handleKind1059EventFull
import com.localpleb.shared.nostr.nip17.wrapMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TraderFallbackTest {
    private val members = listOf(BUYER, SELLER, MEDIATOR).map { it.drop(2) }
    private val session = "ab".repeat(32)

    // Fixed public fixture values only. No secret nonce is needed to sign the trader leaf.
    private fun invitation(sats: Long) = EventFactory.createUnsignedEvent(members.first(), 14,
        initialContent(initContent(members, sats, "Test").withTreeTerms(sats), session, 1700000000, BUYER + SELLER), {
            members.forEach { p(it) }
            raw("localpleb-order", "regtest-v1:$session")
            raw(TREE_DIRECT, DIRECT_VERSION)
        }, 1700000000)

    @Test
    fun heldSettlementAllowsOnlyStatusOnConfirmedFunding() {
        val order = OrderRequest.parse(invitation(100_000), members.last())
        val contract = assertNotNull(order.agentEscrow)
        val receipt = RegtestReceipt("ef".repeat(32), 1, 2, false, 101)
        val quote = RegtestQuote(order.rumor.id, contract.buyerKey, contract.sellerKey, contract.mediatorKey,
            contract.address, order.order.sats, contract.disputeBlocks)
        val state = EscrowState(EscrowPhase.SETTLEMENT_HELD, order.mediator, null, null, emptyList(),
            "LEP-01", "regtest", 1, roleCommands = true)
        val held = OrderUpdate(6, quote, receipt, state)
        fun read(update: OrderUpdate) = order.readReply(order.reply(update))
        val verified = read(held)
        for (party in members.take(2)) assertEquals(listOf(EscrowAction.STATUS), verified.actionsFor(party, order))
        assertFalse(verified.signingReady)
        assertFails { read(held.copy(state = state.copy(requestedBy = order.initiator))) }
        assertFails { read(held.copy(state = state.copy(availableActions = listOf(EscrowAction.RELEASE)))) }
        assertFails { read(held.copy(receipt = null)) }
        assertFails { read(held.copy(receipt = receipt.copy(height = 0, confirmations = 0))) }
    }

    @Test
    fun traderNoticeRequiresBothWitnessSignaturesAndConsistentDepth() {
        val order = OrderRequest.parse(invitation(100_000), members.last())
        val contract = assertNotNull(order.agentEscrow)
        val receipt = RegtestReceipt("ef".repeat(32), 1, 2, false, 101)
        val coin = FundingCoin("regtest", receipt.txid, 1, 102, 2, contract.scriptPubKey, 100_000)
        val quote = RegtestQuote(order.rumor.id, contract.buyerKey, contract.sellerKey, contract.mediatorKey,
            contract.address, coin.sats, contract.disputeBlocks)
        for (refund in listOf(false, true)) {
            val plan = TraderFallback(order, receipt, refund, coin)
            fun signature(n: Int): String {
                val key = PrivateKey(n.toString().padStart(64, '0').hexToByteArray())
                val signed = plan.sign(key, coin, plan.spend)
                return Json.parseToJsonElement(signed.content).jsonObject.getValue("Signature").jsonPrimitive.content
            }
            val proof = TraderProof(102, signature(2), signature(1))
            val notice = PayoutNotice(plan.spend.txid, 1, session, refund, traderProof = proof)
            val phase = if (refund) EscrowPhase.REFUNDED else EscrowPhase.COMPLETED
            val state = EscrowState(phase, order.mediator, null, null, emptyList(), "LEP-01", "regtest", 1, true)
            fun read(value: PayoutNotice) = order.readReply(order.reply(OrderUpdate(4, quote, receipt, state, payout = value)))
            assertEquals(notice, read(notice).payout)
            assertFails { read(notice.copy(traderProof = proof.copy(counterpartySignature = proof.initiatorSignature))) }
            assertFails { read(notice.copy(traderProof = proof.copy(initiatorSignature = proof.counterpartySignature))) }
            assertFails { read(notice.copy(confirmations = 2)) }
            assertFails { read(notice.copy(mediated = true)) }
            assertFails { read(notice.copy(txid = order.releaseProposal(receipt, 4, refund).txid)) }
        }
    }

    @Test
    fun authenticatedTraderSignaturesRequireTheSameReviewedSpend() {
        val keys = (1..3).map { PrivateKey(it.toString().padStart(64, '0').hexToByteArray()) }
        val init = invitation(100_000)
        assertTrue(OrderRequest.isRequest(init))
        assertFails { OrderRequest.parse(init.copy(id = "00".repeat(32)), members.last()) }
        val order = OrderRequest.parse(init, members.last())
        val peer = OrderRequest.parse(assertNotNull(handleKind1059EventFull(
            wrapMessage(keys[0], init, members[1]), keys[1])), members.last())
        assertEquals(order.keyReference, peer.keyReference)
        val contract = assertNotNull(order.agentEscrow)
        val receipt = RegtestReceipt("ef".repeat(32), 1, 1, false, 101)
        val coin = FundingCoin("regtest", receipt.txid, 1, 101, 1, contract.scriptPubKey, 100_000)
        val payout = TraderFallback(order, receipt, false, coin)
        val refund = TraderFallback(order, receipt, true, coin)
        assertEquals(98_592L, payout.fees.net)
        assertEquals(99_678L, refund.fees.net)
        assertNotEquals(payout.spend.txid, refund.spend.txid)
        assertFails { payout.sign(keys[2], coin, payout.spend) }
        assertFails { payout.sign(keys[0], coin.copy(network = "testnet3"), payout.spend) }
        assertFails { payout.sign(keys[0], coin.copy(confirmations = 0), payout.spend) }
        assertFails { payout.sign(keys[0], coin, refund.spend) }
        assertFails { payout.sign(keys[0], coin, payout.spend.copy(unsignedTx = "00")) }
        val old = RegtestEscrow(contract.buyerKey, contract.sellerKey, contract.mediatorKey, 144)
        assertFails { TraderFallback(order, receipt, false, coin.copy(script = old.scriptPubKey)) }
        for (review in listOf(payout, refund)) {
            val other = TraderFallback(peer, receipt, review.refund, coin)
            val first = review.sign(keys[0], coin, review.spend)
            val second = other.sign(keys[1], coin, other.spend)
            val sealed = wrapMessage(keys[1], second, members[0])
            assertFails { handleKind1059EventFull(sealed, keys[2]) }
            val delivered = assertNotNull(handleKind1059EventFull(sealed, keys[0]))
            review.verify(coin, delivered)
            val bound = TraderFallback(order, receipt, review.refund, coin, init.id)
            assertFails { bound.verify(coin, delivered) }
            val signedCopy = bound.sign(keys[1], coin, review.spend)
            bound.verify(coin, signedCopy)
            assertFails { TraderFallback(order, receipt, review.refund, coin, session).verify(coin, signedCopy) }
            assertFalse(delivered.tags.any { members.last() in it })
            val signed = review.assemble(coin, first, delivered)
            assertEquals(signed, other.assemble(coin, first, second))
            assertFails { review.assemble(coin, first, first) }
            assertFails { review.assemble(coin.copy(index = 2), first, second) }
            assertFails { review.assemble(coin.copy(sats = 99_999), first, second) }
            assertFails { review.assemble(coin, first, second.copy(content = second.content + " ")) }
            assertFails { (if (review.refund) payout else refund).assemble(coin, first, second) }
        }
        assertTrue(order.releaseProposal(receipt, 1).sellerSat == 98_692L)
        assertEquals(98_514L, order.mediationPlan(receipt.copy(confirmations = 144), false)
            .let { coin.sats - it.mining - assertNotNull(it.service).sats })
    }
}
