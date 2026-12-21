package com.localpleb.shared.escrow

import fr.acinq.bitcoin.ByteVector
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.Crypto
import fr.acinq.bitcoin.OutPoint
import fr.acinq.bitcoin.ScriptWitness
import fr.acinq.bitcoin.Transaction
import fr.acinq.bitcoin.TxId
import fr.acinq.bitcoin.crypto.musig2.IndividualNonce
import fr.acinq.bitcoin.psbt.Psbt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class EscrowVectorTest {
    private val vector = checkNotNull(javaClass.getResourceAsStream("/escrow-v1.json")).bufferedReader().use {
        Json.parseToJsonElement(it.readText()).jsonObject
    }
    private val keys = vector.getValue("keys").jsonObject
    private val contract = RegtestEscrow(
        keys.text("buyer"), keys.text("seller"), keys.text("mediator"), vector.text("delayBlocks").toInt()
    )
    private val outpoint = vector.text("outpoint").split(':').let { OutPoint(TxId(it.first()), it.last().toLong()) }

    @Test
    fun replayReferenceSpends() {
        assertEquals(vector.text("address"), contract.address)
        assertEquals(vector.text("scriptPubKey"), contract.scriptPubKey)
        assertEquals(vector.text("internalKey"), contract.internalKey)
        assertEquals(vector.text("merkleRoot"), contract.merkleRoot)
        val funding = Transaction.read(vector.text("fundingTx"))
        assertEquals(OutPoint(funding, 0), outpoint)
        assertEquals(contract.scriptPubKey, funding.txOut.single().publicKeyScript.toHex())
        replay("cooperative", null)
        replay("buyerClaim", Fallback.BUYER_MEDIATED)
        replay("sellerClaim", Fallback.SELLER_MEDIATED)
    }

    private fun replay(name: String, path: Fallback?) {
        val row = vector.getValue(name).jsonObject
        val plan = RegtestSpend(
            contract, outpoint, vector.text("amountSat").toLong(), vector.text("feeSat").toLong(), path
        )
        assertEquals(row.text("unsignedTx"), Transaction.write(plan.tx).toHexString())
        assertEquals(row.text("sighash"), plan.digest.toHex())
        val stack = row.strings("witness").map { ByteVector.fromHex(it) }
        val signed = if (path == null) {
            val nonces = row.strings("publicNonces").map { IndividualNonce(it) }
            val partials = row.strings("partialSignatures").map { ByteVector32(it) }
            assertEquals(row.text("aggregateNonce"), assertNotNull(IndividualNonce.aggregate(nonces).right).toString())
            assertFailsWith<IllegalArgumentException> { plan.settle(nonces, partials.reversed()) }
            plan.settle(nonces, partials)
        } else {
            plan.fallback(ScriptWitness(stack.take(2)))
        }
        assertEquals(stack, signed.txIn.single().witness.stack)
        val bytes = Transaction.write(signed)
        assertEquals(row.text("signedTx"), bytes.toHexString())
        assertEquals(row.text("txid"), signed.txid.toString())
        assertEquals(row.text("wtxid"), Crypto.hash256(bytes).reversedArray().toHexString())
        row.getValue("psbt").jsonObject.forEach { (stage, encoded) ->
            val packet = assertNotNull(Psbt.read(Base64.getDecoder().decode(encoded.jsonPrimitive.content)).right, stage)
            assertEquals(plan.tx, packet.global.tx)
            assertEquals(packet, Psbt.read(Psbt.write(packet)).right)
            if (stage == "final") assertEquals(signed, packet.extract().right)
        }
    }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.strings(name: String) = getValue(name).jsonArray.map { it.jsonPrimitive.content }
}
