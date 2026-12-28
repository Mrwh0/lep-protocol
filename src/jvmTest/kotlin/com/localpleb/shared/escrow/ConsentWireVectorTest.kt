package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.generateRandomKeyPair
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.util.EventTemplate
import fr.acinq.bitcoin.ScriptFlags
import fr.acinq.bitcoin.Transaction
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

internal class DisposableJournal : NonceJournal {
    private val entries = mutableMapOf<String, ByteArray>()
    override suspend fun insert(binding: String, seed: ByteArray) {
        check(binding !in entries)
        entries[binding] = seed.copyOf()
    }
    override suspend fun take(binding: String) = checkNotNull(entries.remove(binding))
}

internal fun OrderRequest.quote(): RegtestQuote {
    val tree = checkNotNull(agentEscrow)
    return RegtestQuote(rumor.id, tree.buyerKey, tree.sellerKey, tree.mediatorKey, tree.address,
        order.sats, tree.disputeBlocks)
}

internal fun phase(status: EscrowPhase, actor: String? = null) = EscrowState(
    status, actor, null, null, status.actions().filterNot {
        (status == EscrowPhase.FUNDED && it == EscrowAction.FULFILLED) ||
            (status == EscrowPhase.FULFILLED && it == EscrowAction.REFUND)
    }, "LEP-01", "regtest", 1, roleCommands = true, signedFulfillment = status == EscrowPhase.FUNDED
)

class ConsentWireVectorTest {
    // Synthetic outpoint. Export only public rumors, never identities or signing state.
    private suspend fun generate(): List<NostrEnvelope> {
        val keys = List(3) { generateRandomKeyPair().first }
        val members = keys.map { it.xOnlyPublicKey().value.toHexString() }
        val order = DisposableJournal().initiate(
            OrderRequest.direct(members[0], members[1], members[2], 100_000, "Refund fixture"), true)
        val pubnonce = DisposableJournal().prepareMediator(order)
        val quote = order.quote()
        val paid = RegtestReceipt("aa".repeat(32), 1, 1, false, 101)
        val plan = order.releaseProposal(paid, 2)
        val contract = order.reply(OrderUpdate(1, quote, null, phase(EscrowPhase.AWAITING_FUNDING),
            mediatorPubnonce = pubnonce))
        val ready = order.reply(OrderUpdate(2, quote, paid, phase(EscrowPhase.FUNDED),
            validation = order.initialValidation(plan), settlement = plan, mediatorPubnonce = pubnonce))
        val consent = SigningRequest(order, order.readReply(ready), ready, order.rumor, true)
            .refundConsent(order.counterparty)
        val pending = order.reply(OrderUpdate(3, quote, paid, phase(EscrowPhase.REFUND_REQUESTED,
            order.counterparty), mediatorPubnonce = pubnonce))
        val mature = paid.copy(confirmations = 144)
        val award = order.approveRefund(mature, 2, consent, keys[2])
        val decision = order.reply(OrderUpdate(4, quote, mature, phase(EscrowPhase.RESOLVED, order.mediator),
            resolution = award, mediatorPubnonce = pubnonce))
        val signed = award.claim(order, decision, keys[0]).message(order)
        fun notice(revision: Long, status: EscrowPhase, depth: Int) = order.reply(OrderUpdate(
            revision, quote, mature, phase(status, order.initiator),
            payout = PayoutNotice(award.plan.txid, depth, signed.id, refund = true, mediated = true),
            mediatorPubnonce = pubnonce))
        return listOf(order.rumor, contract, ready, consent, pending, decision, signed,
            notice(5, EscrowPhase.BROADCAST, 0), notice(6, EscrowPhase.REFUNDED, 1))
    }

    @Test
    fun replayAgreedRefund() = runTest {
        val name = "seller-last-consent-v6.json"
        val text = if (System.getenv("LEP_GENERATE_REFUND_VECTOR") == "1") {
            val file = Path.of("build", name)
            proposalJson.encodeToString(generate()).also { Files.writeString(file, it + "\n") }
        } else checkNotNull(javaClass.getResourceAsStream("/$name")).bufferedReader().use { it.readText() }
        val messages = Json.decodeFromString<List<NostrEnvelope>>(text)
        for (rumor in messages) {
            val canonical = EventTemplate(rumor.kind, rumor.tags, rumor.content, rumor.createdAt)
                .toCanonicalJson(rumor.pubkey)
            assertEquals(sha256(canonical.encodeToByteArray()).toHexString(), rumor.id)
        }
        val order = OrderRequest.parse(messages.first(), messages[1].pubkey)
        val updates = listOf(1, 2, 4, 5, 7, 8).map { order.readReply(messages[it]) }
        assertEquals((1L..6L).toList(), updates.map { it.revision })
        assertEquals(1, updates.map { it.mediatorPubnonce }.distinct().size)
        assertEquals(listOf(EscrowPhase.AWAITING_FUNDING, EscrowPhase.FUNDED, EscrowPhase.REFUND_REQUESTED,
            EscrowPhase.RESOLVED, EscrowPhase.BROADCAST, EscrowPhase.REFUNDED), updates.map { it.phase })
        val receipt = checkNotNull(updates[3].receipt)
        order.verifyRefundConsent(receipt, 2, messages[3])
        val award = checkNotNull(updates[3].resolution)
        assertEquals(messages[3].id, award.consentId)
        assertFails { award.verify(order, receipt.copy(confirmations = 143)) }
        val claim = checkNotNull(SignedRelease.parse(messages[6].content))
        award.verifyClaim(order, messages[5], messages[6], claim)
        val tx = Transaction.read(claim.signedTx)
        val input = order.releaseSpend(receipt, refund = true, mediated = true).inputs[0]
        tx.correctlySpends(mapOf(tx.txIn.single().outPoint to input), ScriptFlags.STANDARD_SCRIPT_VERIFY_FLAGS)
        assertEquals(listOf(98_514L, 1_000L), tx.txOut.map { it.amount.sat })
        assertEquals(486L, award.plan.mining)
        val notice = PayoutNotice(tx.txid.toString(), 0, messages[6].id, refund = true, mediated = true)
        assertEquals(notice, updates[4].payout)
        assertEquals(notice.copy(confirmations = 1), updates[5].payout)
    }
}
