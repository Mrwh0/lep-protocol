package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.generateRandomKeyPair
import com.localpleb.shared.nostr.EventFactory
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettlementFeesTest {
    @Test
    fun canonicalFeeTermsRejectSupersededOrderFormats() = runBlocking {
        val identities = List(3) { generateRandomKeyPair().first }
        val (buyer, seller, operator) = identities.map { it.xOnlyPublicKey().value.toHexString() }
        val journal = object : NonceJournal {
            override suspend fun insert(binding: String, seed: ByteArray) = Unit
            override suspend fun take(binding: String): ByteArray = error("Not signing")
        }
        fun draft(sats: Long) = OrderRequest.direct(buyer, seller, operator, sats, "Service")
        val coin = RegtestReceipt("ab".repeat(32), 2, 144, false, 101)
        assertNull(journal.initiate(draft(32999)).mediatorOutput)
        val order = journal.initiate(draft(33000))
        val init = order.rumor
        assertEquals(330L, order.mediatorOutput?.sats)
        assertEquals(32362L, order.releaseProposal(coin, 1).sellerSat)
        assertEquals(32184L, order.settlementFees(false, true).net)
        assertEquals(32778L, order.releaseProposal(coin, 1, true).sellerSat)
        assertEquals(32600L, order.settlementFees(true, true).net)
        val changed = EventFactory.createUnsignedEvent(buyer, init.kind, init.content.replace(": 330,", ": 331,"), {
            init.tags.forEach { (key, value) -> raw(key, value) }
        }, init.createdAt)
        assertTrue(changed.id != init.id)
        assertFails { OrderRequest.parse(changed, operator) }
        assertFails { order.recoverFeeKey(identities.first()) }
        order.recoverFeeKey(identities.last()).value.fill(0)
        val old = draft(33000)
        val source = old.rumor
        val body = initialContent(source.content, old.invitationId, source.createdAt, init.initialPublicNonce())
        for (version in listOf(3, 4)) {
            val oldOrder = EventFactory.createUnsignedEvent(buyer, source.kind, body, {
                source.tags.forEach { (key, value) -> raw(key, value) }
                raw("localpleb-escrow-direct-v$version", DIRECT_VERSION)
            }, source.createdAt)
            assertTrue(!OrderRequest.isRequest(oldOrder))
            assertFails { OrderRequest.parse(oldOrder, operator) }
        }
    }
}
