package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.generateRandomKeyPair
import com.localpleb.shared.crypto.signHashSchnorr
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.nip17.handleKind1059EventFull
import com.localpleb.shared.nostr.nip17.wrapMessage
import fr.acinq.bitcoin.Script
import fr.acinq.bitcoin.ScriptFlags
import fr.acinq.bitcoin.ScriptTree
import fr.acinq.bitcoin.ScriptWitness
import fr.acinq.bitcoin.SigHash
import fr.acinq.bitcoin.SpentOutputs
import fr.acinq.bitcoin.Transaction
import fr.acinq.bitcoin.TxOut
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import fr.acinq.bitcoin.PrivateKey as BitcoinKey

class CompactWireTest {
    private val keys = List(3) { generateRandomKeyPair().first }
    private val members = keys.map { it.xOnlyPublicKey().value.toHexString() }
    private val draft = OrderRequest.direct(members[0], members[1], members[2], 180_000, "City bicycle")

    private fun NostrEnvelope.assertHeading(type: String, status: String) {
        val fields = Json.parseToJsonElement(content).jsonObject
        assertEquals(JsonPrimitive(type), fields["type"])
        assertEquals(JsonPrimitive(status), fields["status"])
        assertFalse("status" in fields.getValue("state").jsonObject)
    }

    private fun NostrEnvelope.changed(body: String = content, tag: String = tags.last().first()) =
        EventFactory.createUnsignedEvent(pubkey, kind, body, {
            tags.dropLast(1).forEach { raw(it.first(), it.last()) }
            raw(tag, tags.last().last())
        }, createdAt)

    @Test
    fun versionIsBoundAtInitiationAndCannotBeDowngraded() = runBlocking {
        val journal = DisposableJournal()
        val compact = journal.initiate(draft, asyncV6 = true)
        assertFails { journal.initiate(compact, asyncV6 = true) }
        val fallback = journal.initiateOrder(draft, asyncV6 = true, compact = false)
        assertFalse(fallback.compactWire)
        assertNotEquals(compact.keyReference, fallback.keyReference)
        assertTrue(compact.compactWire && compact.asyncV6 && compact.supportsAgreedRefund)
        assertEquals(compact.order.sats, fallback.order.sats)
        val old = fallback.rumor
        val fresh = compact.rumor
        assertEquals(draft.orderId, compact.orderId)
        assertNotEquals(compact.orderId, compact.initEventId)
        assertEquals(JsonPrimitive(compact.orderId), Json.parseToJsonElement(fresh.content).jsonObject["order_id"])
        assertFails { OrderRequest.parse(fresh.changed(fresh.content.replace(compact.orderId, members[1])), members[2]) }
        assertFails { OrderRequest.parse(fresh.changed(tag = ASYNC_DIRECT), members[2]) }
        assertFails { OrderRequest.parse(old.changed(tag = COMPACT_DIRECT), members[2]) }
        assertFails { OrderRequest.parse(fresh.changed(tag = "localpleb-escrow-direct-v8"), members[2]) }
        assertFails { OrderRequest.parse(fresh.changed(fresh.content.replace("pubnonce", "PublicNonce")), members[2]) }
        val mediator = DisposableJournal()
        suspend fun contract(order: OrderRequest) = order.reply(OrderUpdate(1, order.quote(), null,
            phase(EscrowPhase.AWAITING_FUNDING), mediatorPubnonce = mediator.prepareMediator(order)))
        val v6 = contract(fallback)
        val v7 = contract(compact)
        val conflicting = journal.initiate(draft, asyncV6 = true)
        assertEquals(compact.orderId, conflicting.orderId)
        assertNotEquals(compact.initEventId, conflicting.initEventId)
        assertFails { conflicting.readReply(v7) }
        val command = EscrowCommand.create(EscrowAction.STATUS, compact, 1).message(members[0], members[2])
        assertEquals(compact.initEventId, EscrowCommand.parse(command, members[2]).initEventId)
        for (id in listOf(compact.orderId, compact.initEventId)) {
            assertFails { EscrowCommand.parse(command.copy(content = command.content.replace(id, members[1])), members[2]) }
        }
        v7.assertHeading("escrow.contract", "pending")
        val historical = v7.content.replace("\"status\":\"pending\",", "")
            .replace("\"state\":{", "\"state\":{\"status\":\"AWAITING_FUNDING\",")
        assertEquals(compact.readReply(v7), compact.readReply(v7.changed(historical)))
        assertFails { compact.readReply(v7.changed(v7.content.replace("pending", "AWAITING_FUNDING"))) }
        assertFails { compact.readReply(v7.changed(v7.content.replace("escrow.contract", "escrow.update"))) }
        assertFails { fallback.readReply(v7) }
        assertFails { compact.readReply(v6) }
        assertFails { compact.readReply(v7.changed(tag = "localpleb-escrow-update-v8")) }
        assertFails { compact.readReply(v7.changed(v7.content.replace("180000", "181000"))) }
        assertFails { compact.readReply(v7.changed(v7.content.replace("pubnonce", "nonce"))) }
        assertFails { compact.readReply(v7.copy(pubkey = members[1])) }
        assertEquals(fallback.quote(), OrderRequest.parse(old, members[2]).readReply(v6).quote)
        assertEquals(compact.quote(), OrderRequest.parse(fresh, members[2]).readReply(v7).quote)
    }

    @Test
    fun declineIsBoundToOneAuthenticatedInitiationAndNeverAQuote() = runBlocking {
        val journal = DisposableJournal()
        val order = journal.initiate(draft, asyncV6 = true)
        val other = journal.initiate(OrderRequest.direct(members[0], members[1], members[2],
            order.order.sats, "City bicycle"), asyncV6 = true)
        for (reason in DeclineReason.entries) {
            val reply = order.decline(reason)
            val wrap = wrapMessage(keys[2], reply, order.initiator)
            val received = checkNotNull(handleKind1059EventFull(wrap, keys[0]))
            assertEquals(reason, order.readDecline(received))
            assertEquals("""{"type":"escrow.update","order_id":"${order.orderId}","status":"declined","reason":"${reason.code}"}""",
                received.content)
            assertFails { order.readReply(received) }
            assertNull(other.readDecline(received))
            assertNull(order.readDecline(order.groupMessage(order.counterparty, reply.content)))
            assertNull(order.readDecline(other.groupMessage(order.mediator, reply.content)))
            assertNull(order.readDecline(order.groupMessage(order.mediator, reply.content.dropLast(1) + ""","address":"x"}""")))
            assertNull(order.readDecline(received.copy(id = "0".repeat(64))))
        }
        val old = "Escrow declined. This mediator is at capacity. Try a new request later. No contract issued. Do not pay."
        assertEquals(DeclineReason.CAPACITY_REACHED, order.readDecline(order.groupMessage(order.mediator, old)))
        assertNull(order.readDecline(order.groupMessage(order.mediator, "$old!")))
    }

    private data class Traffic(val bodies: Int, val rumors: Int, val perRecipient: List<Int>, val retry: Int)

    @Test
    fun compareAuthenticatedPayouts() = runBlocking {
        val listing = EventFactory.createSignedEvent(members[1], 30018,
            """{"id":"bike","stall_id":"s","name":"City bicycle","currency":"SAT","price":180000}"""
        ) { signHashSchnorr(it, keys[1]) }
        val product = OrderRequest.create(members[0], members[2], listing, agent = true)
        val legacy = OrderRequest.parse(product.rumor, members[2])
        assertEquals(product.rumor.id, legacy.orderId)
        assertNotEquals(product.orderId, legacy.orderId)
        assertFails { DisposableJournal().initiate(legacy, asyncV6 = true) }
        val baseline = payout(product, false)
        val compact = payout(product, true)
        assertTrue(compact.bodies < baseline.bodies)
        assertTrue(compact.rumors < baseline.rumors)
        assertTrue(compact.perRecipient.zip(baseline.perRecipient).all { (new, old) -> new < old })
        assertTrue(compact.retry < baseline.retry)
    }

    private suspend fun payout(product: OrderRequest, compact: Boolean): Traffic {
        val start = TimeSource.Monotonic.markNow()
        val buyer = DisposableJournal()
        val operator = DisposableJournal()
        val order = buyer.initiateOrder(product, asyncV6 = true, compact = compact)
        assertEquals(if (compact) product.orderId else order.initEventId, order.orderId)
        val pubnonce = operator.prepareMediator(order)
        val coin = RegtestReceipt("12".repeat(32), 0, 1, false, 101)
        val plan = order.releaseProposal(coin, 3)
        val quote = order.quote()
        val contract = order.reply(OrderUpdate(1, quote, null, phase(EscrowPhase.AWAITING_FUNDING),
            mediatorPubnonce = pubnonce))
        val detected = order.reply(OrderUpdate(2, quote, coin.copy(confirmations = 0, height = 0),
            phase(EscrowPhase.UNCONFIRMED), mediatorPubnonce = pubnonce))
        val ready = order.reply(OrderUpdate(3, quote, coin, phase(EscrowPhase.FUNDED),
            validation = order.initialValidation(plan), settlement = plan, mediatorPubnonce = pubnonce))
        val funded = order.readReply(ready)
        assertEquals(plan, funded.settlement)
        assertEquals(pubnonce, order.readReply(contract).mediatorPubnonce)
        assertFails { order.signFulfillment(funded, detected, order.rumor, keys[1]) }
        if (compact) {
            detected.assertHeading("escrow.update", "unconfirmed")
            val unconfirmedFunding = checkNotNull(order.readReply(detected).funding)
            assertEquals("unconfirmed", unconfirmedFunding.status)
            assertEquals(0, unconfirmedFunding.confirmations)
            val confirmed = order.reply(OrderUpdate(3, quote, coin, phase(EscrowPhase.FUNDED),
                mediatorPubnonce = pubnonce))
            confirmed.assertHeading("escrow.update", "confirmed")
            ready.assertHeading("escrow.update", "confirmed")
            assertTrue(funded.signingReady)
            val confirmedFunding = checkNotNull(order.readReply(confirmed).funding)
            assertEquals("confirmed", confirmedFunding.status)
            assertEquals(1, confirmedFunding.confirmations)
            assertEquals(confirmedFunding, funded.funding)
            for (depth in 2..3) {
                val deeper = order.reply(OrderUpdate(3, quote, coin.copy(confirmations = depth),
                    phase(EscrowPhase.FUNDED), mediatorPubnonce = pubnonce))
                assertEquals(confirmedFunding.copy(confirmations = depth), order.readReply(deeper).funding)
            }
            assertFails { order.readReply(confirmed.changed(confirmed.content.replace("confirmed", "ready"))) }
            assertEquals(funded, order.readReply(ready.changed(ready.content.replace("confirmed", "ready"))))
            assertFails { order.readReply(ready.changed(ready.content.replace("confirmed", "unconfirmed"))) }
            assertFails { order.readReply(detected.changed(detected.content.replace("unconfirmed", "confirmed"))) }
            assertFails { order.readReply(ready.changed(ready.content.replace("escrow.update", "escrow.funded"))) }
            val disputed = order.reply(OrderUpdate(4, quote, coin, phase(EscrowPhase.DISPUTED, order.initiator),
                mediatorPubnonce = pubnonce))
            disputed.assertHeading("escrow.update", "disputed")
            assertEquals(EscrowPhase.DISPUTED, order.readReply(disputed).phase)
            assertFalse(ready.content.contains(plan.unsignedTx) || ready.content.contains(plan.psbt))
            assertFails { order.readReply(ready.changed(ready.content.replace(plan.txid, coin.txid))) }
            assertFails { order.readReply(ready.changed(ready.content.replace("available_actions", "commands"))) }
            assertFails { order.readReply(ready.changed(ready.content.replace("validation", "missing"))) }
        }
        val packet = order.signFulfillment(funded, ready, order.rumor, keys[1])
        val fulfilled = packet.message(order)
        assertEquals(packet, order.readPacket(fulfilled, plan))
        val forbiddenRefund = packet.copy(type = SIGNED_REFUND).message(order)
        assertTrue(checkNotNull(SigningPacket.parse(forbiddenRefund.content)).refund)
        assertFails { order.readPacket(forbiddenRefund, plan) }
        assertFails { operator.authorizeFulfillment(order, coin, 3, fulfilled, packet.pubnonce, keys[2]) }
        val partialSig = operator.authorizeFulfillment(order, coin, 3, fulfilled, pubnonce, keys[2])
        assertFails { operator.authorizeFulfillment(order, coin, 3, fulfilled, pubnonce, keys[2]) }
        val proof = SigningValidation(fulfilled.id, packet.sessionId, packet.expiresAt)
        val authorized = order.reply(OrderUpdate(4, quote, coin, phase(EscrowPhase.FULFILLED, order.counterparty),
            validation = proof, mediatorPubnonce = pubnonce, mediatorPartialSig = partialSig))
        if (compact) authorized.assertHeading("escrow.update", "fulfilled")
        assertFails { buyer.release(order, authorized, ready, keys[0]) }
        val release = buyer.release(order, authorized, fulfilled, keys[0])
        assertFails { buyer.release(order, authorized, fulfilled, keys[0]) }
        val signed = release.message(order)
        checkNotNull(SignedRelease.parse(signed.content)).verify(order, signed, plan, proof)
        val tx = Transaction.read(release.signedTx)
        val spend = order.releaseSpend(coin)
        tx.correctlySpends(mapOf(tx.txIn.single().outPoint to spend.inputs[0]), ScriptFlags.STANDARD_SCRIPT_VERIFY_FLAGS)
        assertEquals(listOf(177_892L, 1_800L), tx.txOut.map { it.amount.sat })
        assertEquals(308L, plan.feeSat)
        fun notice(revision: Long, status: EscrowPhase, depth: Int) = order.reply(OrderUpdate(
            revision, quote, coin, phase(status, order.initiator), payout = PayoutNotice(plan.txid, depth, signed.id),
            mediatorPubnonce = pubnonce))
        val broadcast = notice(5, EscrowPhase.BROADCAST, 0)
        val confirmed = notice(6, EscrowPhase.COMPLETED, 1)
        val history = listOf(order.rumor, contract, detected, ready, fulfilled, authorized, signed, broadcast, confirmed)
        Files.writeString(Path.of("build", "wire-${if (compact) 7 else 6}.json"), Json.encodeToString(history))
        val copies = List(3) { recipient ->
            history.map { rumor ->
                val wrap = wrapMessage(keys[members.indexOf(rumor.pubkey)], rumor, members[recipient])
                assertEquals(rumor.copy(sig = null), handleKind1059EventFull(wrap, keys[recipient]))
                Json.encodeToString(wrap).encodeToByteArray().size
            }
        }
        // An exact retry of one lost funded copy; no lookup or second signature.
        val traffic = Traffic(history.sumOf { it.content.encodeToByteArray().size },
            history.sumOf { Json.encodeToString(it.copy(sig = null)).encodeToByteArray().size },
            copies.map { it.sum() }, copies[1][3])
        println("compact=$compact $traffic elapsed=${start.elapsedNow()}")
        val restored = OrderRequest.parse(order.rumor, order.mediator)
        val updates = (history.asReversed() + ready).filter(OrderRequest::isUpdate)
            .distinctBy { it.id }.map(restored::readReply).sortedBy { it.revision }
        assertEquals(listOf(EscrowPhase.AWAITING_FUNDING, EscrowPhase.UNCONFIRMED, EscrowPhase.FUNDED,
            EscrowPhase.FULFILLED, EscrowPhase.BROADCAST, EscrowPhase.COMPLETED), updates.map { it.phase })
        assertEquals(1, updates.last().payout?.confirmations)
        if (compact) compareWitness(tx, spend)
        return traffic
    }

    // Same transaction shape and three required approvals. Add one leaf above the existing tree.
    private fun compareWitness(tx: Transaction, spend: RegtestSpend) {
        val participants = keys.map { BitcoinKey(it.value) }
        val script = participants.mapIndexed { i, key ->
            "20" + key.publicKey().toHex().drop(2) + if (i == 2) "ac" else "ad"
        }.joinToString("")
        val leaf = ScriptTree.Leaf(script, Script.TAPROOT_LEAF_TAPSCRIPT)
        val tree = ScriptTree.Branch(leaf, spend.tree)
        val internalKey = BitcoinKey(generateRandomKeyPair().first.value).publicKey().xOnly()
        val prevout = TxOut(spend.inputs[0].amount, Script.pay2tr(internalKey, tree))
        val inputs = SpentOutputs(listOf(prevout))
        val signatures = participants.reversed().map {
            tx.signInputTaprootScriptPath(it, 0, inputs, SigHash.SIGHASH_DEFAULT, leaf.hash())
        }
        fun verify(witness: ScriptWitness) = tx.updateWitness(0,
            Script.witnessScriptPathPay2tr(internalKey, leaf, witness, tree)).also {
            it.correctlySpends(mapOf(tx.txIn.single().outPoint to prevout), ScriptFlags.STANDARD_SCRIPT_VERIFY_FLAGS)
        }
        for (i in signatures.indices) assertFails { verify(ScriptWitness(signatures.filterIndexed { j, _ -> j != i })) }
        val scriptPath = verify(ScriptWitness(signatures))
        val stripped = Transaction.write(spend.tx).size
        fun weight(t: Transaction) = stripped * 3 + Transaction.write(t).size
        assertEquals(616, weight(tx))
        assertEquals(915, weight(scriptPath))
    }
}
