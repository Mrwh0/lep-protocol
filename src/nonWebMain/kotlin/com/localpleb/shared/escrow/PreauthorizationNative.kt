package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.util.SecureRNG
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.OutPoint
import fr.acinq.bitcoin.PublicKey
import fr.acinq.bitcoin.SigHash
import fr.acinq.bitcoin.Transaction
import fr.acinq.bitcoin.TxId
import fr.acinq.bitcoin.crypto.musig2.IndividualNonce
import fr.acinq.bitcoin.crypto.musig2.Musig2
import fr.acinq.bitcoin.utils.Either
import fr.acinq.bitcoin.PrivateKey as BitcoinKey

private fun Preauthorization.plan() = RegtestSpend(
    contract, OutPoint(TxId(funding.txid), funding.vout.toLong()), terms.sats, terms.mining,
    sellerOutput = terms.destination().p2trScript(), service = terms.service()
)

internal actual fun V6Award.buildSpend(): TraderSpend {
    val funding = plan.funding
    val original = RegtestSpend(plan.contract, OutPoint(TxId(funding.txid), funding.vout.toLong()),
        plan.terms.sats, plan.terms.mining, sellerOutput = destination.p2trScript(), service = service)
    val tx = original.tx.copy(txIn = listOf(original.tx.txIn.single().copy(sequence = delay.toLong())))
    val digest = tx.hashForSigningTaprootScriptPath(0, original.inputs, SigHash.SIGHASH_DEFAULT,
        ByteVector32(plan.contract.leafHash(path)))
    return TraderSpend(tx.txid.toString(), Transaction.write(tx).toHexString(), digest.toHex())
}

internal actual fun Preauthorization.delayedSpend(): TraderSpend {
    val original = plan()
    val tx = original.tx.copy(txIn = listOf(original.tx.txIn.single().copy(sequence = V6_RECOVERY_BLOCKS.toLong())))
    val digest = tx.hashForSigningTaprootScriptPath(0, original.inputs, SigHash.SIGHASH_DEFAULT,
        ByteVector32(checkNotNull(contract.cooperativeHash)))
    return TraderSpend(tx.txid.toString(), Transaction.write(tx).toHexString(), digest.toHex())
}

internal actual fun Preauthorization.keySpend(): TraderSpend {
    val plan = plan()
    return TraderSpend(plan.tx.txid.toString(), Transaction.write(plan.tx).toHexString(), plan.digest.toHex())
}

internal actual fun Preauthorization.matchesParent(parent: ByteArray, unsigned: Boolean): Boolean {
    val tx = Transaction.read(parent)
    if (unsigned && (tx.txIn.size !in 1..100 || tx.txOut.size !in 1..2 ||
            tx.txIn.any { it.witness.stack.isNotEmpty() || it.signatureScript.size() != 0 })) return false
    return tx.txid.toString() == funding.txid && Transaction.write(tx).contentEquals(parent) &&
        tx.txOut.indices.singleOrNull { tx.txOut[it].publicKeyScript.toHex() == contract.scriptPubKey } == funding.vout &&
        tx.txOut[funding.vout].amount.sat == terms.sats
}

private fun RegtestSpend.nonce(role: Int, seed: ByteArray) =
    Musig2.generateNonce(ByteVector32(seed), Either.Right(keys[role]), keys, digest, null)

private fun RegtestSpend.round(nonces: List<String>) = requireNotNull(
    Musig2.taprootSession(tx, 0, inputs, keys, nonces.map { IndividualNonce(it) }, tree).right
)

internal actual fun Preauthorization.publicNonce(role: Int, seed: ByteArray) =
    plan().nonce(role, seed).second.toByteArray().toHexString()

internal actual fun Preauthorization.signPart(
    role: Int, seed: ByteArray, key: PrivateKey, nonces: List<String>
): String {
    val plan = plan()
    return requireNotNull(plan.round(nonces).sign(plan.nonce(role, seed).first, BitcoinKey(key.value)).right).toHex()
}

internal actual fun Preauthorization.verifyPart(role: Int, signature: String, nonces: List<String>): Boolean {
    val plan = plan()
    return plan.round(nonces).verify(ByteVector32(signature), IndividualNonce(nonces[role]), plan.keys[role])
}

internal actual fun Preauthorization.combine(nonces: List<String>, signatures: List<String>) =
    requireNotNull(plan().round(nonces).aggregateSigs(signatures.map { ByteVector32(it) }).right).toHex()

private fun RegtestEscrow.earlyNonce(role: Int, seed: ByteArray) =
    listOf(buyerKey, sellerKey, mediatorKey).map { PublicKey.fromHex(it) }.let { keys ->
        Musig2.generateNonce(ByteVector32(seed), Either.Right(keys[role]), keys, null, null)
    }

internal actual fun RegtestEscrow.beforeFunding(role: Int, seed: ByteArray) =
    earlyNonce(role, seed).second.toByteArray().toHexString()

internal actual fun SellerLastSession.signSaved(
    role: Int, seed: ByteArray, key: PrivateKey, pubnonces: List<String>
): String {
    val nonce = contract.earlyNonce(role, seed)
    return requireNotNull(order.releaseSpend(receipt, false).round(pubnonces).sign(nonce.first, BitcoinKey(key.value)).right).toHex()
}

internal actual fun SellerLastSession.signLast(key: PrivateKey, initiatorPubnonce: String, mediatorPubnonce: String): Pair<String, String> {
    // ACINQ exposes NonceGen, not BIP-327 DeterministicSign. Never derive a session seed from public data.
    val seed = SecureRNG.nextBytes(SEED_SIZE)
    try {
        val plan = order.releaseSpend(receipt, false)
        val (secret, pub) = plan.nonce(1, seed)
        val nonce = pub.toByteArray().toHexString()
        val ctx = plan.round(listOf(initiatorPubnonce, nonce, mediatorPubnonce))
        return nonce to requireNotNull(ctx.sign(secret, BitcoinKey(key.value)).right).toHex()
    } finally {
        seed.fill(0)
    }
}

internal actual fun SellerLastSession.verifyPartialSig(role: Int, partialSig: String, pubnonces: List<String>): Boolean {
    val plan = order.releaseSpend(receipt, false)
    return plan.round(pubnonces).verify(ByteVector32(partialSig), IndividualNonce(pubnonces[role]), plan.keys[role])
}

internal actual fun SellerLastSession.aggregatePartialSigs(pubnonces: List<String>, partialSigs: List<String>) =
    requireNotNull(order.releaseSpend(receipt, false).round(pubnonces).aggregateSigs(partialSigs.map { ByteVector32(it) }).right).toHex()
