package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.SecureSigner
import com.localpleb.shared.crypto.generateRandomKeyPair
import com.localpleb.shared.crypto.signHashSchnorr
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse

class SellerLastRecoveryTest {
    @Test
    fun restoreWithoutChatAndRecheckBothDelays() = restore(false)

    @Test
    fun restoreCompactOrderWithoutChat() = restore(true)

    private fun restore(compact: Boolean) = runTest {
        val keys = List(3) { generateRandomKeyPair().first }
        val members = keys.map { it.xOnlyPublicKey().value.toHexString() }
        val journal = object : NonceJournal {
            override suspend fun insert(binding: String, seed: ByteArray) = Unit
            override suspend fun take(binding: String): ByteArray = error("No signing session")
        }
        val draft = OrderRequest.direct(members[0], members[1], members[2], 100000, "Speaker")
        val order = journal.initiateOrder(draft, asyncV6 = true, compact = compact)
        val receipt = RegtestReceipt("ab".repeat(32), 1, 1, false, 101)
        fun coin(depth: Int) = FundingCoin("regtest", receipt.txid, 1, 100 + depth, depth,
            checkNotNull(order.agentEscrow).scriptPubKey, 100000)
        members.forEachIndexed { i, owner ->
            val signer = SecureSigner(owner) { signHashSchnorr(it, keys[i]) }
            val text = SellerLastRecovery.export(order, receipt, coin(1), signer)
            assertFalse(keys.any { it.value.toHexString() in text })
            val id = order.rumor.id
            assertFails { SellerLastRecovery.read(text, id, members[(i + 1) % 3]) }
            assertFails { SellerLastRecovery.read(text, "00".repeat(32), owner) }
            assertFails { SellerLastRecovery.read(text.replace(receipt.txid, "cd".repeat(32)), id, owner) }
            assertFails { SellerLastRecovery.read(text.replace("100000", "200000"), id, owner) }
            val restored = SellerLastRecovery.read(text, id, owner)
            assertFails { restored.plans(coin(144).copy(script = "00")) }
            assertFails { restored.plans(coin(144).copy(tip = 245)) }
            assertEquals(0, restored.plans(coin(143)).size)
            assertEquals(2, restored.plans(coin(144)).size)
            assertEquals(2, restored.plans(coin(1007)).size)
            assertEquals(4, restored.plans(coin(1008)).values.distinct().size)
        }
    }
}
