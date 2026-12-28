package com.localpleb.shared.escrow.threeleaf

import com.localpleb.shared.bitcoin.BitcoinNetwork
import com.localpleb.shared.crypto.generateRandomKeyPair
import com.localpleb.shared.crypto.signHashSchnorr
import com.localpleb.shared.escrow.EscrowAction
import com.localpleb.shared.escrow.EscrowPhase
import com.localpleb.shared.escrow.EscrowState
import com.localpleb.shared.escrow.NonceJournal
import com.localpleb.shared.escrow.OrderRequest
import com.localpleb.shared.escrow.OrderUpdate
import com.localpleb.shared.escrow.RegtestQuote
import com.localpleb.shared.escrow.RegtestReceipt
import com.localpleb.shared.escrow.SIGNED_REFUND
import com.localpleb.shared.escrow.SigningRequest
import com.localpleb.shared.escrow.SigningValidation
import com.localpleb.shared.escrow.approveRefund
import com.localpleb.shared.escrow.authorizeFulfillment
import com.localpleb.shared.escrow.initialValidation
import com.localpleb.shared.escrow.initiate
import com.localpleb.shared.escrow.newOrderId
import com.localpleb.shared.escrow.prepareMediator
import com.localpleb.shared.escrow.refundConsent
import com.localpleb.shared.escrow.release
import com.localpleb.shared.escrow.releaseProposal
import com.localpleb.shared.escrow.signFulfillment
import com.localpleb.shared.escrow.verifyRefundConsent
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.nip17.handleKind1059EventFull
import com.localpleb.shared.nostr.nip17.wrapMessage
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class AsyncV6Test {
    private class Journal : NonceJournal {
        private val seeds = mutableMapOf<String, ByteArray>()
        override suspend fun insert(binding: String, seed: ByteArray) {
            require(binding !in seeds)
            seeds[binding] = seed.copyOf()
        }
        override suspend fun take(binding: String) = checkNotNull(seeds.remove(binding))
    }

    @Test
    fun sellerJoinsOnlyAfterConfirmedFunding() = trade(direct = false)

    @Test
    fun directEscrowAlsoRejectsCooperativeRefund() = trade(direct = true)

    @Test
    fun testnetListing() = trade(false, BitcoinNetwork.TESTNET3)

    @Test
    fun testnetDirect() = trade(true, BitcoinNetwork.TESTNET3)

    private fun trade(direct: Boolean, network: BitcoinNetwork = BitcoinNetwork.REGTEST) = runTest {
        val keys = List(3) { generateRandomKeyPair().first }
        val members = keys.map { it.xOnlyPublicKey().value.toHexString() }
        val listing = EventFactory.createSignedEvent(members[1], 30018,
            """{"id":"p","stall_id":"s","name":"Speaker","currency":"SAT","price":100000}"""
        ) { signHashSchnorr(it, keys[1]) }
        val purchase = newOrderId()
        val draft = if (direct) OrderRequest.direct(members[0], members[1], members[2], 7500, "Test")
            else OrderRequest.create(members[0], members[2], listing, agent = true, orderId = purchase)
        if (!direct) assertEquals(purchase, draft.orderId)
        assertTrue(draft.orderId != draft.rumor.id)
        fun receive(from: Int, to: Int, message: NostrEnvelope): NostrEnvelope {
            assertEquals(members, message.tags.filter { it.first() == "p" }.map { it[1] })
            return checkNotNull(handleKind1059EventFull(wrapMessage(keys[from], message, members[to]), keys[to]))
        }
        val a = Journal()
        val m = Journal()
        val selected = draft.draftFor(network)
        assertEquals(draft.orderId, selected.orderId)
        val buyer = a.initiate(selected, asyncV6 = true)
        val order = OrderRequest.parse(receive(0, 2, buyer.rumor), members[2])
        assertEquals(draft.orderId, buyer.orderId)
        assertEquals(draft.orderId, order.orderId)
        assertEquals(buyer.rumor.id, order.initEventId)
        assertTrue(order.orderId != order.initEventId)
        val tree = checkNotNull(order.agentEscrow)
        val nonce = m.prepareMediator(order)
        assertFails { m.prepareMediator(order) }
        val quote = RegtestQuote(order.orderId, tree.buyerKey, tree.sellerKey, tree.mediatorKey,
            tree.address, order.order.sats, tree.disputeBlocks)
        assertEquals(network, order.network)
        assertTrue(order.compactWire && order.asyncV6)
        assertTrue("\"pubnonce\":" in buyer.rumor.content && "\"amount_sat\":" in buyer.rumor.content)
        assertTrue(quote.address.startsWith(network.hrp + "1p"))
        val initial = EscrowState(EscrowPhase.AWAITING_FUNDING, null, null, null, emptyList(),
            "LEP-01", network.id, 1, true)
        val contract = order.reply(OrderUpdate(1, quote, null, initial, mediatorPubnonce = nonce))
        assertEquals("1", contract.tags.last().last())
        if (network == BitcoinNetwork.TESTNET3) {
            assertTrue(network.genesis in contract.content && network.genesis in buyer.rumor.content)
            assertFails { buyer.readReply(contract.copy(content = contract.content.replace(network.genesis, "00"))) }
            assertFails { buyer.draftFor(BitcoinNetwork.REGTEST) }
            assertFails { a.initiate(draft.draftFor(network), asyncV6 = false) }
        }
        val payment = buyer.readReply(receive(2, 0, contract))
        assertEquals("escrow.payment.request", payment.type)
        assertEquals(quote.paymentUri, payment.paymentUri)
        assertFails { buyer.readReply(contract.copy(content = contract.content.replace(tree.address, "changed"))) }
        val receipt = RegtestReceipt("ef".repeat(32), 0, 1, false, 120)
        val plan = order.releaseProposal(receipt, 2)
        val ready = order.reply(OrderUpdate(2, quote, receipt, EscrowState(EscrowPhase.FUNDED,
            null, null, null, listOf(EscrowAction.REFUND, EscrowAction.DISPUTE), "LEP-01", network.id, 1, true, true),
            validation = order.initialValidation(plan), settlement = plan, mediatorPubnonce = nonce))
        val seller = OrderRequest.parse(receive(0, 1, buyer.rumor), members[2])
        val source = receive(2, 1, ready)
        val current = seller.readReply(source)
        val request = SigningRequest(seller, current, source, seller.rumor)
        assertTrue(request.canRefund)
        val consent = receive(1, 2, request.copy(refund = true).refundConsent(members[1]))
        val mature = receipt.copy(confirmations = 144)
        assertFails { order.approveRefund(receipt, 2, consent, keys[2]) }
        assertFails { order.verifyRefundConsent(mature, 3, consent) }
        assertFails { order.verifyRefundConsent(mature.copy(index = 1), 2, consent) }
        assertFails { order.verifyRefundConsent(mature, 2, consent.copy(pubkey = members[0])) }
        assertFails { order.verifyRefundConsent(mature, 2, consent.copy(tags = consent.tags.dropLast(1))) }
        val decision = order.approveRefund(mature, 2, consent, keys[2])
        assertEquals(consent.id, decision.consentId)
        assertEquals(if (direct) null else 1000L, decision.plan.service?.sats)
        assertEquals(if (direct) 400L else 486L, decision.plan.mining)
        assertFails { seller.signFulfillment(current, source, seller.rumor, keys[1], refund = true) }
        val packet = seller.signFulfillment(current, source, seller.rumor, keys[1])
        val rejected = packet.copy(type = SIGNED_REFUND).message(seller)
        assertFails { m.authorizeFulfillment(order, receipt, 2, rejected, nonce, keys[2]) }
        val contribution = receive(1, 2, packet.message(seller))
        assertFails { m.authorizeFulfillment(order, receipt, 2, contribution, packet.pubnonce, keys[2]) }
        assertFails { m.authorizeFulfillment(order, receipt.copy(index = 1), 2, contribution, nonce, keys[2]) }
        val auth = m.authorizeFulfillment(order, receipt, 2, contribution, nonce, keys[2])
        assertFails { m.authorizeFulfillment(order, receipt, 2, contribution, nonce, keys[2]) }
        val phase = EscrowPhase.FULFILLED
        val confirmed = OrderUpdate(3, quote, receipt, EscrowState(phase, members[1], null, null,
            phase.actions() - EscrowAction.REFUND, "LEP-01", network.id, 1, true), mediatorPubnonce = nonce,
            mediatorPartialSig = auth, validation = SigningValidation(contribution.id, packet.sessionId, packet.expiresAt))
        val signed = receive(1, 0, contribution)
        assertFails { a.release(buyer, order.reply(confirmed.copy(mediatorPartialSig = "00".repeat(32))), signed, keys[0]) }
        val approved = receive(2, 0, order.reply(confirmed))
        val release = a.release(buyer, approved, signed, keys[0])
        assertTrue(!release.refund)
        assertTrue(release.signedTx.contains(checkNotNull(packet.unsignedTx).drop(8).dropLast(8)))
        assertFails { a.release(buyer, approved, signed, keys[0]) }
    }
}
