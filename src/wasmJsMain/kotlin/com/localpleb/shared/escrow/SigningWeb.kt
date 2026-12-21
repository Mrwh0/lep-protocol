@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@file:Suppress("UnusedParameter", "TooManyFunctions") // Each JS interop expression needs a top-level function.

package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.Taproot
import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.util.Bech32
import com.localpleb.shared.crypto.util.sha256
import kotlin.io.encoding.Base64
import kotlin.js.JsAny
import kotlin.js.JsModule
import kotlin.js.js

@JsModule("@scure/btc-signer/transaction")
private external object Bitcoin {
    val Transaction: JsAny
}

@JsModule("@scure/btc-signer/musig2")
private external object Musig {
    val Session: JsAny
    val nonceGen: JsAny
    fun nonceAggregate(nonces: JsAny): JsAny
}

private fun bytes(hex: String): JsAny = js("Uint8Array.from(hex.match(/../g), b => parseInt(b, 16))")
private fun allocate(size: Int): JsAny = js("new Uint8Array(size)")
private fun put(array: JsAny, i: Int, value: Int): Unit = js("{ array[i] = value; }")
private fun clear(array: JsAny): Unit = js("{ array.fill(0); }")

private inline fun <T> ByteArray.withBytes(block: (JsAny) -> T): T {
    val buffer = allocate(size)
    return try {
        forEachIndexed { i, value -> put(buffer, i, value.toInt()) }
        block(buffer)
    } finally {
        clear(buffer)
    }
}

private fun transaction(ctor: JsAny): JsAny = js("new ctor({version:2, lockTime:0})")
private fun prevout(script: JsAny, amount: String): JsAny = js("({script,amount:BigInt(amount)})")
private fun input(tx: JsAny, txid: String, index: Int, witnessUtxo: JsAny, tapInternalKey: JsAny): Unit =
    js("{ tx.addInput({txid,index,sequence:0xfffffffd,witnessUtxo,tapInternalKey}); }")
private fun output(tx: JsAny, script: JsAny, amount: String): Unit =
    js("{ tx.addOutput({script,amount:BigInt(amount)}); }")
private fun digest(tx: JsAny, script: JsAny, amount: String): JsAny =
    js("tx.preimageWitnessV1(0,[script],0,[BigInt(amount)])")
private fun raw(tx: JsAny): JsAny = js("tx.unsignedTx")
private fun psbt(tx: JsAny): JsAny = js("tx.toPSBT()")
private fun csvInput(tx: JsAny, txid: String, index: Int, witnessUtxo: JsAny, sequence: Int): Unit =
    js("{ tx.addInput({txid,index,sequence,witnessUtxo}); }")
private fun leafDigest(tx: JsAny, script: JsAny, amount: String, leaf: JsAny): JsAny =
    js("tx.preimageWitnessV1(0,[script],0,[BigInt(amount)],-1,leaf,0xc0)")

internal actual fun OrderRequest.buildMediation(coin: RegtestReceipt, refund: Boolean): MediationPlan {
    val contract = requireNotNull(agentEscrow)
    val tx = transaction(Bitcoin.Transaction)
    val script = bytes(contract.scriptPubKey)
    val amount = order.sats.toString()
    csvInput(tx, coin.txid, coin.index, prevout(script, amount), contract.disputeBlocks)
    output(tx, destinationScript(refund), (order.sats - MEDIATION_FEE).toString())
    val unsigned = exportHex(raw(tx))
    val id = sha256(sha256(unsigned.hexToByteArray())).reversedArray().toHexString()
    val hash = leafDigest(tx, script, amount, bytes(contract.script(refund.leaf())))
    return MediationPlan(id, unsigned, exportHex(hash))
}

private fun OrderRequest.destinationScript(refund: Boolean): JsAny {
    val (hrp, words, encoding) = Bech32.decode(destination(refund))
    require(hrp == "bcrt" && encoding == Bech32.Encoding.Bech32m && words.first().toInt() == 1)
    return bytes("5120" + Bech32.five2eight(words, 1).toHexString())
}

internal actual fun OrderRequest.buildRelease(
    receipt: RegtestReceipt, revision: Long, refund: Boolean
): ReleaseProposal {
    val escrow = requireNotNull(agentEscrow)
    val destination = destination(refund)
    val tx = transaction(Bitcoin.Transaction)
    val script = bytes(escrow.scriptPubKey)
    val amount = order.sats.toString()
    input(tx, receipt.txid, receipt.index, prevout(script, amount), bytes(escrow.internalKey))
    output(tx, destinationScript(refund), (order.sats - RELEASE_FEE).toString())
    val unsigned = exportHex(raw(tx))
    val id = sha256(sha256(unsigned.hexToByteArray())).reversedArray().toHexString()
    return ReleaseProposal(rumor.id, revision, receipt.txid, receipt.index, order.sats, RELEASE_FEE,
        order.sats - RELEASE_FEE, destination, id, unsigned, exportHex(digest(tx, script, amount)),
        Base64.encode(exportHex(psbt(tx)).hexToByteArray()))
}

private fun generate(fn: JsAny, key: JsAny, output: JsAny, hash: JsAny?, seed: JsAny): JsAny =
    js("fn(key,undefined,output,hash ?? undefined,undefined,seed)")
private fun secret(pair: JsAny): JsAny = js("pair.secret")
private fun publicPart(pair: JsAny): JsAny = js("pair.public")
private fun session(ctor: JsAny, nonce: JsAny, keys: JsAny, hash: JsAny, tweak: JsAny): JsAny =
    js("new ctor(nonce,keys,hash,[tweak],[true])")
private fun partial(ctx: JsAny, nonce: JsAny, key: JsAny): JsAny = js("ctx.sign(nonce,key)")
private fun aggregate(ctx: JsAny, partials: JsAny): JsAny = js("ctx.partialSigAgg(partials)")

internal actual fun OrderRequest.aggregateRelease(
    coin: RegtestReceipt,
    plan: ReleaseProposal,
    fulfillment: SigningPacket,
    partial: String
): String {
    require(coin.txid == plan.fundingTxId && coin.index == plan.vout)
    val nonces = publicKeys(requireNotNull(fulfillment.buyerNonce), fulfillment.publicNonce)
    val context = requireNotNull(agentEscrow).context(nonces, bytes(plan.sighash))
    return exportHex(aggregate(context, publicKeys(partial, requireNotNull(fulfillment.partialSignature))))
}
private fun verify(ctx: JsAny, signature: JsAny, nonces: JsAny): Boolean =
    js("ctx.partialSigVerify(signature,nonces,1)")

private fun RegtestEscrow.context(nonces: JsAny, hash: JsAny): JsAny {
    val tweak = Taproot.tapTweakHash(internalKey.hexToByteArray(), merkleRoot.hexToByteArray())
    return session(Musig.Session, Musig.nonceAggregate(nonces), publicKeys(buyerKey, sellerKey),
        hash, bytes(tweak.toHexString()))
}

internal actual fun initialNonce(contract: RegtestEscrow, seed: ByteArray): String {
    val pair = seed.withBytes {
        generate(Musig.nonceGen, bytes(contract.buyerKey), bytes(contract.outputKey), null, it)
    }
    return try {
        exportHex(publicPart(pair))
    } finally {
        clear(secret(pair))
    }
}

internal actual fun localNonce(
    order: OrderRequest,
    receipt: RegtestReceipt,
    seller: Boolean,
    seed: ByteArray,
    refund: Boolean
): LocalNonce {
    val contract = requireNotNull(order.agentEscrow)
    val hash = bytes(order.releaseProposal(receipt, 1, refund).sighash)
    val signer = if (seller) contract.sellerKey else contract.buyerKey
    val message = if (order.precommitted && !seller) null else hash
    val pair = seed.withBytes { generate(Musig.nonceGen, bytes(signer), bytes(contract.outputKey), message, it) }
    return object : LocalNonce {
        override val publicNonce = exportHex(publicPart(pair))
        override fun discard() = clear(secret(pair))
        override fun sign(key: PrivateKey, buyer: String, seller: String): String {
            require(publicNonce == if (signer == contract.buyerKey) buyer else seller)
            val ctx = contract.context(publicKeys(buyer, seller), hash)
            return key.value.withBytes { exportHex(partial(ctx, secret(pair), it)) }
        }
    }
}

internal actual fun verifySellerPartial(order: OrderRequest, receipt: RegtestReceipt, packet: SigningPacket): Boolean {
    val plan = order.releaseProposal(receipt, 1, packet.refund)
    return requireNotNull(order.agentEscrow).verifyContribution(plan.sighash,
        requireNotNull(packet.buyerNonce), packet.publicNonce, requireNotNull(packet.partialSignature))
}

internal fun RegtestEscrow.verifyContribution(hash: String, buyer: String, seller: String, signature: String): Boolean {
    val nonces = publicKeys(buyer, seller)
    return verify(context(nonces, bytes(hash)), bytes(signature), nonces)
}
