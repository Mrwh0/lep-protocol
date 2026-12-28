package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.util.EventTemplate
import fr.acinq.bitcoin.ScriptFlags
import fr.acinq.bitcoin.Transaction
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/** Public post-decryption examples. Replaying a transcript must never invoke a signer. */
class SettlementWireVectorTest {
    @Serializable
    private data class Example(
        val scenario: String, val network: String, val mediator: String, val deposit: FundingCoin,
        val messages: Map<String, NostrEnvelope>
    )

    private val cases = checkNotNull(javaClass.getResourceAsStream("/seller-last-settlement-v6.json"))
        .bufferedReader().use { Json.parseToJsonElement(it.readText()) }.jsonObject.getValue("cases")
        .jsonArray.map { Json.decodeFromJsonElement<Example>(it) }.associateBy { it.scenario }

    @Test
    fun listingPayout() = cases.getValue("cooperative").replay()

    @Test
    fun reviewedRefund() = cases.getValue("disputedRefund").replay()

    @Test
    fun reviewedPayoutBelowServiceThreshold() = cases.getValue("disputedPayout").replay()

    private fun Example.replay() {
        for (rumor in messages.values) {
            val canonical = EventTemplate(rumor.kind, rumor.tags, rumor.content, rumor.createdAt)
                .toCanonicalJson(rumor.pubkey)
            assertEquals(sha256(canonical.encodeToByteArray()).toHexString(), rumor.id)
            assertTrue(rumor.kind == 14 && rumor.sig.isNullOrEmpty())
        }
        val order = OrderRequest.parse(messages.getValue("init"), mediator)
        assertTrue(order.asyncV6)
        assertEquals(network, order.network.id)
        val payment = order.readReply(messages.getValue("payment"))
        assertEquals(EscrowPhase.AWAITING_FUNDING, payment.phase)
        val nonce = checkNotNull(payment.mediatorPubnonce)
        val funded = order.readReply(messages.getValue("funded"))
        val receipt = checkNotNull(funded.receipt)
        deposit.validate(order, receipt, mediated = false)
        fun update(name: String, phase: EscrowPhase, revision: Long): OrderUpdate {
            val next = order.readReply(messages.getValue(name))
            assertEquals(nonce, next.mediatorPubnonce)
            assertEquals(phase, next.phase)
            assertEquals(revision, next.revision)
            assertEquals(null, next.state?.error)
            assertEquals(receipt.copy(confirmations = checkNotNull(next.receipt).confirmations), next.receipt)
            return next
        }
        update("funded", EscrowPhase.FUNDED, payment.revision + 1)
        val signed = messages.getValue("signed")
        val release = checkNotNull(SignedRelease.parse(signed.content))
        if (scenario == "cooperative") {
            val auth = update("authorized", EscrowPhase.FULFILLED, funded.revision + 1)
            verifyRelease(order, funded, auth, release)
        } else {
            val open = update("disputed", EscrowPhase.DISPUTED, funded.revision + 1)
            val decision = update("resolution", EscrowPhase.RESOLVED, open.revision + 1)
            verifyAward(order, open, decision, release)
        }
        val tx = Transaction.read(release.signedTx)
        val input = order.releaseSpend(receipt, release.refund, release.mediated).inputs[0]
        tx.correctlySpends(mapOf(tx.txIn.single().outPoint to input), ScriptFlags.STANDARD_SCRIPT_VERIFY_FLAGS)
        assertEquals(release.txid, tx.txid.toString())
        val notice = PayoutNotice(release.txid, 0, signed.id, release.refund, release.mediated)
        assertEquals(notice, update("broadcast", EscrowPhase.BROADCAST, release.revision + 1).payout)
        val final = if (release.refund) EscrowPhase.REFUNDED else EscrowPhase.COMPLETED
        assertEquals(notice.copy(confirmations = 1), update("confirmed", final, release.revision + 2).payout)
    }

    private fun Example.verifyRelease(
        order: OrderRequest, funded: OrderUpdate, auth: OrderUpdate, release: SignedRelease
    ) {
        val receipt = checkNotNull(funded.receipt)
        val plan = order.fundingPlan(funded, messages.getValue("funded"))
        val fulfillment = messages.getValue("fulfillment")
        val packet = order.readPacket(fulfillment, plan)
        packet.checkTime(fulfillment.createdAt)
        packet.checkTime(messages.getValue("signed").createdAt)
        assertFails { packet.checkTime(order.deadline) }
        assertEquals(SigningValidation(fulfillment.id, order.invitationId, order.deadline), auth.validation)
        val offer = order.initialOffer(plan)
        packet.verifyFulfillment(order, receipt, offer)
        val round = SellerLastSession(order, receipt)
        round.verifiedPartialSigs(packet, auth)
        assertFails { packet.copy(partialSig = auth.mediatorPartialSig).verifyFulfillment(order, receipt, offer) }
        assertFails { round.verifiedPartialSigs(packet, auth.copy(mediatorPartialSig = packet.partialSig)) }
        assertEquals("escrow.release", release.type)
        val proof = checkNotNull(auth.validation)
        release.verify(order, messages.getValue("signed"), plan, proof)
        assertFails { release.verify(order, messages.getValue("signed"), plan, proof.copy(reference = order.rumor.id)) }
    }

    private fun Example.verifyAward(
        order: OrderRequest, open: OrderUpdate, decision: OrderUpdate, claim: SignedRelease
    ) {
        val command = messages.getValue("command")
        val dispute = EscrowCommand.parse(command, mediator)
        assertEquals(EscrowAction.DISPUTE, dispute.type)
        assertEquals(order.rumor.id, dispute.orderId)
        assertEquals(open.revision - 1, dispute.revision)
        assertEquals(dispute.requestId, open.state?.requestId)
        assertEquals(command.pubkey, open.state?.requestedBy)
        assertEquals(order.members.take(2).single { it != command.pubkey }, EscrowCommand.peer(command))
        val evidence = messages.getValue("evidence")
        assertTrue(evidence.pubkey in order.members.take(2) && evidence.content.startsWith("/evidence "))
        assertEquals(order.groupMessage(evidence.pubkey, evidence.content).tags, evidence.tags)
        val award = checkNotNull(decision.resolution)
        val coin = checkNotNull(decision.receipt)
        assertEquals(scenario == "disputedRefund", award.refund)
        assertEquals(null, award.consentId)
        assertFails { award.verify(order, coin.copy(confirmations = 143)) }
        val terms = buildJsonObject {
            put("OrderId", order.rumor.id)
            put("Revision", open.revision)
            put("RequestedBy", command.pubkey)
            put("FundingTxId", coin.txid)
            put("Vout", coin.index)
            put("FirstEligibleHeight", coin.height + checkNotNull(order.agentEscrow).disputeBlocks)
            put("Outcome", if (award.refund) "refund" else "payout")
            put("Destination", award.destination)
            put("AmountSat", order.settlementFees(award.refund, mediated = true).net)
            put("FeeSat", award.plan.mining)
            award.plan.service?.putFields(this)
        }
        assertEquals(sha256((terms.toString() + evidence.id).encodeToByteArray()).toHexString(), award.review)
        val resolution = messages.getValue("resolution")
        val signed = messages.getValue("signed")
        award.verifyClaim(order, resolution, signed, claim)
        assertFails { award.verifyClaim(order, resolution, signed.copy(pubkey = mediator), claim) }
        val stale = claim.copy(reference = evidence.id)
        assertFails { award.verifyClaim(order, resolution, stale.message(order), stale) }
    }
}
