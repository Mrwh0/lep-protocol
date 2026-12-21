package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.util.SecureRNG
import fr.acinq.bitcoin.ByteVector
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.OutPoint
import fr.acinq.bitcoin.PrivateKey
import fr.acinq.bitcoin.ScriptFlags
import fr.acinq.bitcoin.ScriptWitness
import fr.acinq.bitcoin.SigHash
import fr.acinq.bitcoin.Transaction
import fr.acinq.bitcoin.TxId
import fr.acinq.bitcoin.crypto.musig2.Musig2
import fr.acinq.bitcoin.psbt.Psbt
import fr.acinq.bitcoin.utils.Either
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RegtestSpendTest {
    private val contract = RegtestEscrow(BUYER, SELLER, MEDIATOR, 144)
    private val outPoint = OutPoint(TxId("11".repeat(32)), 1)
    private val buyer = PrivateKey.fromHex("01".padStart(64, '0'))
    private val seller = PrivateKey.fromHex("02".padStart(64, '0'))
    private val mediator = PrivateKey.fromHex("03".padStart(64, '0'))

    private fun spend(path: Fallback? = null) = RegtestSpend(contract, outPoint, 100_000, 1_000, path)

    @Test
    fun coreSighashesAndUnsignedPsbtRoundTrip() {
        val expected = mapOf(
            null to "3fc71cb810ff586003642b67cf9f0c9ca11ac26e536c2fa7476e8da755d5f89c",
            Fallback.BUYER_MEDIATED to "4d5709a49c8aeff7ca97c8b21cb5cd6fef15244548efa342e7e3d0e0c059804f",
            Fallback.SELLER_MEDIATED to "cc3525eb91cefdbf3abd2ffad8b397f6757971bbfebd889dfa9206b69ff85035"
        )
        expected.forEach { (path, digest) ->
            val plan = spend(path)
            assertEquals(digest, plan.digest.toHex())
            val psbt = plan.unsignedPsbt()
            assertEquals(psbt, Psbt.read(Psbt.write(psbt)).right)
        }
    }

    @Test
    fun tweakedCooperativeSettlementAndNonceConsumption() {
        val plan = spend()
        fun fresh(key: PrivateKey) = Musig2.generateNonce(
            ByteVector32(SecureRNG.nextBytes(32)), Either.Left(key), plan.keys, plan.digest, null
        )
        val abandoned = fresh(buyer)
        val a = fresh(buyer)
        val b = fresh(seller)
        assertNotEquals(abandoned.second, a.second)
        val session = plan.session(a.second, b.second)
        val nonces = listOf(a.second, b.second)
        val first = checkNotNull(session.sign(a.first, buyer).right)
        val second = checkNotNull(session.sign(b.first, seller).right)
        assertTrue(session.sign(a.first, buyer).isLeft)
        val partials = listOf(first, second)
        val signed = plan.settle(nonces, partials)
        assertEquals(64, signed.txIn.single().witness.stack.single().size())
        assertFailsWith<IllegalArgumentException> { plan.settle(nonces, partials.reversed()) }
        assertFailsWith<IllegalArgumentException> { plan.settle(listOf(abandoned.second, b.second), partials) }
        val changed = RegtestSpend(contract, outPoint, 100_000, 2_000)
        assertFailsWith<IllegalArgumentException> { changed.settle(nonces, partials) }
        reject(plan, signed.copy(txOut = changed.tx.txOut))
    }

    @Test
    fun scriptPathsRequireCorrectSignersAndProofs() {
        for (path in Fallback.entries) {
            val plan = spend(path)
            val party = if (path == Fallback.SELLER_MEDIATED) seller else buyer
            val other = if (party == seller) buyer else seller
            val signatures = listOf(sign(plan, mediator), sign(plan, party))
            val signed = plan.fallback(ScriptWitness(signatures))
            val stack = signed.txIn.single().witness.stack
            val badProof = stack.last().toByteArray().also { it[it.lastIndex] = (it.last() + 1).toByte() }
            reject(plan, signed.updateWitness(0, ScriptWitness(stack.dropLast(1) + ByteVector(badProof))))
            assertFails { plan.fallback(ScriptWitness(listOf(sign(plan, mediator)))) }
            assertFails { plan.fallback(ScriptWitness(listOf(sign(plan, party)))) }
            assertFails { plan.fallback(ScriptWitness(listOf(sign(plan, mediator), sign(plan, other)))) }
            assertFails { plan.fallback(ScriptWitness(listOf(sign(plan, other), sign(plan, party)))) }
        }
    }

    @Test
    fun bothClaimsRejectShortDisabledAndTimeBasedSequencesEvenWithValidSignatures() {
        for (path in Fallback.entries) {
            val plan = spend(path)
            val party = if (path == Fallback.SELLER_MEDIATED) seller else buyer
            for (sequence in listOf(143L, 0xfffffffdL, 0x00400090L)) {
                val early = plan.tx.copy(txIn = listOf(plan.tx.txIn.single().copy(sequence = sequence)))
                val stack = listOf(
                    sign(plan, mediator, early),
                    sign(plan, party, early),
                    ByteVector.fromHex(contract.script(path)),
                    ByteVector.fromHex(contract.controlBlock(path))
                )
                reject(plan, early.updateWitness(0, ScriptWitness(stack)))
            }
        }
    }

    private fun sign(plan: RegtestSpend, key: PrivateKey, tx: Transaction = plan.tx) =
        tx.signInputTaprootScriptPath(
            key, 0, plan.inputs, SigHash.SIGHASH_DEFAULT, ByteVector32(contract.leafHash(checkNotNull(plan.path)))
        )

    private fun reject(plan: RegtestSpend, tx: Transaction) {
        assertFails {
            tx.correctlySpends(mapOf(outPoint to plan.inputs[0]), ScriptFlags.STANDARD_SCRIPT_VERIFY_FLAGS)
        }
    }
}
