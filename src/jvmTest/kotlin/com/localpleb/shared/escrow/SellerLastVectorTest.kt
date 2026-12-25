package com.localpleb.shared.escrow

import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.nip17.CHAT_MESSAGE
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class SellerLastVectorTest {
    @Test
    fun replayUnsignedSettlementPaths() {
        val keys = checkNotNull(javaClass.getResourceAsStream("/escrow-v1.json")).bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject.getValue("keys").jsonObject
        }
        val points = listOf("buyer", "seller", "mediator").map { keys.getValue(it).jsonPrimitive.content }
        val members = points.map { it.drop(2) }
        val session = "aa".repeat(32)
        val terms = DirectTerms(100000, "Regtest vector").content(members).withTreeTerms(100000, async = true)
        val created = 1_750_000_000L
        val init = initialContent(terms, session, created, points[0] + points[1])
        val rumor = EventFactory.createUnsignedEvent(members.first(), CHAT_MESSAGE, init, {
            members.forEach { p(it) }
            raw("localpleb-order", "regtest-v1:$session")
            raw(ASYNC_DIRECT, DIRECT_VERSION)
        }, created)
        val order = OrderRequest.parse(rumor, members.last())
        val tree = checkNotNull(order.agentEscrow)
        val receipt = RegtestReceipt("bb".repeat(32), 1, 1008, false, 101)
        val payout = order.releaseProposal(receipt, 2)
        val actual = buildJsonObject {
            put("warning", "Synthetic Regtest input and public test points only. Never fund or sign.")
            put("init", Json.encodeToJsonElement(rumor))
            put("funding", Json.encodeToJsonElement(receipt))
            put("keyReference", order.keyReference)
            put("internalKey", tree.internalKey)
            put("merkleRoot", tree.merkleRoot)
            put("scriptPubKey", tree.scriptPubKey)
            put("addresses", Json.encodeToJsonElement(checkNotNull(order.agentAddresses).let {
                mapOf("escrow" to it.escrow, "refund" to it.refund, "payout" to it.payout)
            }))
            putJsonObject("keyPathPayout") {
                put("txid", payout.txid)
                put("unsignedTx", payout.unsignedTx)
                put("sighash", payout.sighash)
                put("mining", payout.feeSat)
                put("net", payout.sellerSat)
                put("service", Json.encodeToJsonElement(payout.service))
            }
            for (path in Fallback.entries) {
                val refund = path == Fallback.BUYER_MEDIATED
                putJsonObject(if (refund) "initiatorRefund" else "counterpartyPayout") {
                    put("blocks", tree.disputeBlocks)
                    put("script", tree.script(path))
                    put("controlBlock", tree.controlBlock(path))
                    put("net", order.settlementFees(refund, mediated = true).net)
                    put("plan", Json.encodeToJsonElement(order.mediationPlan(receipt, refund)))
                }
            }
            putJsonObject("traderRecovery") {
                put("blocks", V6_RECOVERY_BLOCKS)
                put("script", checkNotNull(tree.cooperativeScript))
                put("controlBlock", checkNotNull(tree.cooperativeControlBlock))
                for (refund in listOf(true, false)) {
                    val spend = order.traderSpend(receipt, refund)
                    val fees = order.traderFees(refund)
                    putJsonObject(if (refund) "refund" else "payout") {
                        put("txid", spend.txid)
                        put("unsignedTx", spend.unsignedTx)
                        put("sighash", spend.sighash)
                        put("mining", fees.mining)
                        put("net", fees.net)
                        put("service", Json.encodeToJsonElement(fees.service))
                    }
                }
            }
        }
        val expected = checkNotNull(javaClass.getResourceAsStream("/seller-last-v6.json"))
        assertEquals(expected.bufferedReader().use { Json.parseToJsonElement(it.readText()) }, actual)
    }
}
