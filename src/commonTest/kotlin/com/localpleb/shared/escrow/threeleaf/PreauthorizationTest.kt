package com.localpleb.shared.escrow.threeleaf

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.escrow.FundingCoin
import com.localpleb.shared.escrow.FundingCommitment
import com.localpleb.shared.escrow.OrderRequest
import com.localpleb.shared.escrow.Preauthorization
import com.localpleb.shared.escrow.PreauthorizedEscrow
import com.localpleb.shared.escrow.ThreeLeafRegtest
import com.localpleb.shared.escrow.contractMessage
import com.localpleb.shared.escrow.verifyContract
import com.localpleb.shared.nostr.EventFactory
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals

class PreauthorizationTest {
    private val keys = (1..3).map { PrivateKey(it.toString().padStart(64, '0').hexToByteArray()) }
    private val members = keys.map { it.xOnlyPublicKey().value.toHexString() }
    private val terms = PreauthorizedEscrow("ab".repeat(32), members[0], members[1], members[2], 100_000, false, 308)

    @Test
    fun separateContractAndFeeTerms() {
        val tree = terms.contract()
        val legacy = ThreeLeafRegtest(tree.buyerKey, tree.sellerKey, tree.mediatorKey)
        assertNotEquals(legacy.internalKey, tree.internalKey)
        assertNotEquals(legacy.address, tree.address)
        assertEquals("02f003b275${legacy.cooperativeScript}", tree.cooperativeScript)
        assertEquals(98_692, terms.net)
        assertEquals(0, terms.copy(refund = true).serviceSat)
        assertEquals(0, terms.copy(sats = 32_999).serviceSat)
        assertEquals(330, terms.copy(sats = 33_000).serviceSat)
        assertFails { terms.copy(mining = 99_000) }
        assertFails { terms.copy(mediator = terms.counterparty) }
        val invitation = terms.invitationMessage()
        terms.checkInvitation(invitation)
        assertFails { terms.copy(mining = 307).checkInvitation(invitation) }
        assertFails { OrderRequest.parse(invitation, terms.mediator) }
    }

    @Test
    fun contractIsCompleteBeforeFunding() {
        val message = terms.contractMessage()
        val contract = terms.verifyContract(message)
        assertEquals(listOf(144, 144, 1008), contract.leaves.map { it.csv })
        assertEquals(listOf(194, 194, 130), contract.leaves.map { it.controlBlock.length })
        assertEquals(terms.destination(), contract.payout)
        val leaves = contract.leaves
        for (changed in listOf(leaves.take(2), leaves.reversed(),
            leaves.take(2) + leaves.last().copy(csv = 144),
            leaves.take(2) + leaves.last().copy(controlBlock = leaves.first().controlBlock))) {
            val altered = EventFactory.createUnsignedEvent(terms.mediator, message.kind,
                Json.encodeToString(contract.copy(leaves = changed)), {
                    message.tags.forEach { (name, value) -> raw(name, value) }
                })
            assertFails { terms.verifyContract(altered) }
        }
    }

    @Test
    fun onlyReviewedSpendCanComplete() {
        // Serialization fixture only. Real wallet parent validity is exercised on Core.
        val script = terms.contract().scriptPubKey
        val body = "01" + "ef".repeat(32) + "0000000000fdffffff01a08601000000000022$script"
        val parent = ("020000000001${body}0140" + "11".repeat(64) + "00000000").hexToByteArray()
        val txid = sha256(sha256("02000000${body}00000000".hexToByteArray())).reversedArray().toHexString()
        val funding = FundingCommitment(txid, 0, sha256(parent).toHexString())
        val plan = Preauthorization(terms, funding, "12".repeat(32))
        val skeleton = "02000000${body}00000000"
        val setup = plan.setup(skeleton)
        assertEquals(plan.spend, terms.readSetup(setup).plan(terms).spend)
        assertFails { terms.copy(mining = 310).readSetup(setup) }
        assertFails { plan.setup(parent.toHexString()) }
        assertFails { plan.setup(skeleton.dropLast(2) + "01") }
        assertFails { Preauthorization(terms, funding.copy(vout = 1), plan.attempt).setup(skeleton) }
        val previous = Preauthorization(terms, funding, "11".repeat(32))
        val abandoned = members.map(previous::prepare)
        val old = previous.round(abandoned.map { it.message })
        assertFails { plan.checkProposal(previous.proposal()) }
        assertFails { plan.round(abandoned.map { it.message }) }
        val first = old.authorize(keys[2], abandoned[2], plan.spend)
        val stale = abandoned.take(2).map { old.saved(it, first) }
        abandoned.forEach { it.close() }
        assertFails { old.checkFunding(abandoned[0], parent, first, stale) }
        val handles = members.map(plan::prepare)
        val nonces = handles.map { it.message }
        assertFails { old.saved(handles[0], first) }
        val other = Preauthorization(terms, funding.copy(vout = 1), plan.attempt)
        assertFails { other.checkProposal(plan.proposal()) }
        assertFails { other.round(nonces) }
        assertFails { plan.round(nonces.take(2) + nonces.first()) }
        val round = plan.round(nonces.reversed())
        val spend = plan.spend
        assertFails { round.verifyAuthorization(first) }
        assertFails { round.authorize(keys[2], handles[2], other.spend) }
        assertFails { round.authorize(keys[0], handles[2], spend) }
        val auth = round.authorize(keys[2], handles[2], spend)
        assertFails { round.authorize(keys[2], handles[2], spend) }
        assertFails { round.verifyAuthorization(auth.copy(content = auth.content.reversed())) }
        val acks = handles.take(2).map { round.saved(it, auth) }
        assertFails { round.checkFunding(handles[0], parent, auth, stale) }
        assertFails { round.checkFunding(handles[0], parent, auth, listOf(acks[0], acks[0])) }
        assertFails { round.checkFunding(handles[0], parent.reversedArray(), auth, acks) }
        round.checkFunding(handles[0], parent, auth, acks)
        val coin = FundingCoin("regtest", txid, 0, 101, 1, script, terms.sats)
        assertFails { round.fulfill(keys[1], handles[1], spend, coin.copy(confirmations = 0), auth) }
        val fulfillment = round.fulfill(keys[1], handles[1], spend, coin, auth)
        assertFails { round.fulfill(keys[1], handles[1], spend, coin, auth) }
        assertFails { round.release(keys[0], handles[0], spend, coin, auth, auth) }
        val signed = round.release(keys[0], handles[0], spend, coin, auth, fulfillment)
        assertEquals(spend.unsignedTx.length + 136, signed.length)
        assertFails { round.release(keys[0], handles[0], spend, coin, auth, fulfillment) }
    }
}
