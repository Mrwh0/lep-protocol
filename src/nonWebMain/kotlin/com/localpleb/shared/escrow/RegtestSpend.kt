package com.localpleb.shared.escrow

import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.OutPoint
import fr.acinq.bitcoin.PublicKey
import fr.acinq.bitcoin.Satoshi
import fr.acinq.bitcoin.Script
import fr.acinq.bitcoin.ScriptFlags
import fr.acinq.bitcoin.ScriptTree
import fr.acinq.bitcoin.ScriptWitness
import fr.acinq.bitcoin.SigHash
import fr.acinq.bitcoin.SpentOutputs
import fr.acinq.bitcoin.Transaction
import fr.acinq.bitcoin.TxIn
import fr.acinq.bitcoin.TxOut
import fr.acinq.bitcoin.crypto.musig2.IndividualNonce
import fr.acinq.bitcoin.crypto.musig2.Musig2
import fr.acinq.bitcoin.crypto.musig2.Session
import fr.acinq.bitcoin.psbt.Psbt

private const val REPLACEABLE_SEQUENCE = 0xfffffffdL
private const val MAX_SATS = 2_100_000_000_000_000L
private const val P2TR_SCRIPT_SIZE = 34

/** Single-input regtest plan. No wallet, signing authority or network access. */
internal class RegtestSpend(
    contract: RegtestEscrow,
    private val outPoint: OutPoint,
    amount: Long,
    fee: Long,
    val path: Fallback? = null,
    sellerOutput: ByteArray? = null,
    service: MediatorOutput? = null
) {
    init {
        contract.network.requireSigning()
        require(amount in 1..MAX_SATS && fee in 1 until amount)
        require(outPoint.index in 0 until UInt.MAX_VALUE.toLong())
        require(sellerOutput == null || sellerOutput.size == P2TR_SCRIPT_SIZE)
    }

    val keys = listOfNotNull(contract.buyerKey, contract.sellerKey, contract.mediatorKey.takeIf { contract.preauthorized })
        .map { PublicKey.fromHex(it) }
    private val internalKey = Musig2.aggregateKeys(keys)
    private val leaves = Fallback.entries.associateWith {
        ScriptTree.Leaf(contract.script(it), Script.TAPROOT_LEAF_TAPSCRIPT)
    }
    private val disputes = ScriptTree.Branch(
        leaves.getValue(Fallback.SELLER_MEDIATED), leaves.getValue(Fallback.BUYER_MEDIATED)
    )
    private val cooperative = contract.cooperativeScript?.let { ScriptTree.Leaf(it, Script.TAPROOT_LEAF_TAPSCRIPT) }
    val tree = cooperative?.let { ScriptTree.Branch(it, disputes) } ?: disputes
    private val prevout = TxOut(Satoshi(amount), Script.pay2tr(internalKey, tree))
    val inputs = SpentOutputs(listOf(prevout))
    private val sequence = if (path == null) REPLACEABLE_SEQUENCE else contract.disputeBlocks.toLong()
    private val recipient = when (path) {
        null, Fallback.SELLER_MEDIATED -> contract.sellerKey
        Fallback.BUYER_MEDIATED -> contract.buyerKey
    }
    // Only the original offline vectors use the raw participant key as a destination.
    private val destination = sellerOutput ?: ("5120" + recipient.drop(2)).hexToByteArray()
    val tx = Transaction(
        version = 2,
        txIn = listOf(TxIn(outPoint, sequence)),
        txOut = listOfNotNull(
            TxOut(Satoshi(amount - fee - (service?.sats ?: 0L)), destination),
            service?.let { TxOut(Satoshi(it.sats), it.address.p2trScript(contract.network)) }
        ),
        lockTime = 0
    )
    val digest = if (path == null) {
        tx.hashForSigningTaprootKeyPath(0, inputs, SigHash.SIGHASH_DEFAULT)
    } else {
        tx.hashForSigningTaprootScriptPath(0, inputs, SigHash.SIGHASH_DEFAULT, leaves.getValue(path).hash())
    }

    init {
        check(prevout.publicKeyScript.toHex() == contract.scriptPubKey)
        cooperative?.let {
            check(Script.ControlBlock.build(internalKey, tree, it).toHex() == contract.cooperativeControlBlock)
        }
        leaves.forEach { (role, leaf) ->
            check(Script.ControlBlock.build(internalKey, tree, leaf).toHex() == contract.controlBlock(role))
        }
    }

    fun unsignedPsbt(): Psbt = checkNotNull(
        Psbt(tx).updateWitnessInput(outPoint, prevout, taprootInternalKey = internalKey).right
    )

    fun session(buyer: IndividualNonce, seller: IndividualNonce): Session {
        require(path == null && keys.size == 2 && buyer != seller)
        return requireNotNull(Musig2.taprootSession(tx, 0, inputs, keys, listOf(buyer, seller), tree).right)
    }

    fun settle(nonces: List<IndividualNonce>, partials: List<ByteVector32>): Transaction {
        require(nonces.size == keys.size && partials.size == keys.size)
        val session = session(nonces.first(), nonces.last())
        require(keys.indices.all { session.verify(partials[it], nonces[it], keys[it]) })
        val signature = requireNotNull(session.aggregateSigs(partials).right)
        return verified(Script.witnessKeyPathPay2tr(signature))
    }

    fun fallback(witness: ScriptWitness): Transaction {
        val leaf = leaves.getValue(requireNotNull(path))
        return verified(Script.witnessScriptPathPay2tr(internalKey, leaf, witness, tree))
    }

    private fun verified(witness: ScriptWitness): Transaction = tx.updateWitness(0, witness).also {
        it.correctlySpends(mapOf(outPoint to prevout), ScriptFlags.STANDARD_SCRIPT_VERIFY_FLAGS)
    }
}
