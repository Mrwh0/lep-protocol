@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@file:Suppress("UnusedParameter", "TooManyFunctions") // Each JS interop expression needs a top-level function.

package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.Taproot
import com.localpleb.shared.crypto.secp.PrivateKey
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
    val deterministicSign: JsAny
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

internal actual fun OrderRequest.traderSpend(receipt: RegtestReceipt, refund: Boolean): TraderSpend {
    val fees = traderFees(refund)
    val contract = requireNotNull(agentEscrow)
    val tx = transaction(Bitcoin.Transaction)
    val script = bytes(contract.scriptPubKey)
    val amount = order.sats.toString()
    if (asyncV6) csvInput(tx, receipt.txid, receipt.index, prevout(script, amount), V6_RECOVERY_BLOCKS)
    else input(tx, receipt.txid, receipt.index, prevout(script, amount), bytes(contract.internalKey))
    output(tx, bytes(destination(refund).p2trScript(network).toHexString()), fees.net.toString())
    fees.service?.let { output(tx, bytes(it.address.p2trScript(network).toHexString()), it.sats.toString()) }
    val unsigned = exportHex(raw(tx))
    val id = sha256(sha256(unsigned.hexToByteArray())).reversedArray().toHexString()
    val hash = leafDigest(tx, script, amount, bytes(requireNotNull(contract.cooperativeScript)))
    return TraderSpend(id, unsigned, exportHex(hash))
}

internal actual fun OrderRequest.buildMediation(coin: RegtestReceipt, refund: Boolean): MediationPlan {
    val contract = requireNotNull(agentEscrow)
    val tx = transaction(Bitcoin.Transaction)
    val script = bytes(contract.scriptPubKey)
    val amount = order.sats.toString()
    csvInput(tx, coin.txid, coin.index, prevout(script, amount), contract.disputeBlocks)
    val fees = addOutputs(tx, refund, mediated = true)
    val unsigned = exportHex(raw(tx))
    val id = sha256(sha256(unsigned.hexToByteArray())).reversedArray().toHexString()
    val hash = leafDigest(tx, script, amount, bytes(contract.script(refund.leaf())))
    return MediationPlan(id, unsigned, exportHex(hash), fees.service, fees.mining)
}

private fun OrderRequest.addOutputs(tx: JsAny, refund: Boolean, mediated: Boolean): SettlementFees {
    val fees = settlementFees(refund, mediated)
    output(tx, bytes(destination(refund).p2trScript(network).toHexString()), fees.net.toString())
    fees.service?.let { output(tx, bytes(it.address.p2trScript(network).toHexString()), it.sats.toString()) }
    return fees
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
    val fees = addOutputs(tx, refund, mediated = false)
    val unsigned = exportHex(raw(tx))
    val id = sha256(sha256(unsigned.hexToByteArray())).reversedArray().toHexString()
    return ReleaseProposal(rumor.id, revision, receipt.txid, receipt.index, order.sats, fees.mining,
        fees.net, destination, id, unsigned, exportHex(digest(tx, script, amount)),
        Base64.encode(exportHex(psbt(tx)).hexToByteArray()), fees.service)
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
    require(coin.txid == plan.fundingTxid && coin.index == plan.vout)
    val nonces = publicKeys(requireNotNull(fulfillment.initiatorPubnonce), fulfillment.pubnonce)
    val context = requireNotNull(agentEscrow).context(nonces, bytes(plan.sighash))
    return exportHex(aggregate(context, publicKeys(partial, requireNotNull(fulfillment.partialSig))))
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
        override val pubnonce = exportHex(publicPart(pair))
        override fun discard() = clear(secret(pair))
        override fun sign(key: PrivateKey, buyer: String, seller: String): String {
            require(pubnonce == if (signer == contract.buyerKey) buyer else seller)
            val ctx = contract.context(publicKeys(buyer, seller), hash)
            return key.value.withBytes { exportHex(partial(ctx, secret(pair), it)) }
        }
    }
}

internal actual fun verifySellerPartial(order: OrderRequest, receipt: RegtestReceipt, packet: SigningPacket): Boolean {
    val plan = order.releaseProposal(receipt, 1, packet.refund)
    return requireNotNull(order.agentEscrow).verifyContribution(plan.sighash,
        requireNotNull(packet.initiatorPubnonce), packet.pubnonce, requireNotNull(packet.partialSig))
}

internal fun RegtestEscrow.verifyContribution(hash: String, buyer: String, seller: String, signature: String): Boolean {
    val nonces = publicKeys(buyer, seller)
    return verify(context(nonces, bytes(hash)), bytes(signature), nonces)
}

internal actual fun Preauthorization.keySpend() = settlement(delayed = false)

internal actual fun Preauthorization.delayedSpend() = settlement(delayed = true)

internal actual fun V6Award.buildSpend() = plan.settlement(delayed = true, award = this)

private fun Preauthorization.settlement(delayed: Boolean, award: V6Award? = null): TraderSpend {
    val tx = transaction(Bitcoin.Transaction)
    val script = bytes(contract.scriptPubKey)
    val amount = terms.sats.toString()
    if (delayed) csvInput(tx, funding.txid, funding.vout, prevout(script, amount), award?.delay ?: V6_RECOVERY_BLOCKS)
    else input(tx, funding.txid, funding.vout, prevout(script, amount), bytes(contract.internalKey))
    output(tx, bytes((award?.destination ?: terms.destination()).p2trScript().toHexString()), (award?.net ?: terms.net).toString())
    val fee = if (award == null) terms.service() else award.service
    fee?.let { output(tx, bytes(it.address.p2trScript().toHexString()), it.sats.toString()) }
    val unsigned = exportHex(raw(tx))
    val id = sha256(sha256(unsigned.hexToByteArray())).reversedArray().toHexString()
    val hash = if (award != null) leafDigest(tx, script, amount, bytes(contract.script(award.path)))
        else if (delayed) leafDigest(tx, script, amount, bytes(checkNotNull(contract.cooperativeScript)))
        else digest(tx, script, amount)
    return TraderSpend(id, unsigned, exportHex(hash))
}

private fun matchesFunding(
    ctor: JsAny, data: JsAny, id: String, index: Int, script: String, sats: String, unsigned: Boolean
): Boolean = js("""(() => {
    try {
        const tx = ctor.fromRaw(data);
        if (unsigned) {
            if (!tx.inputsLength || tx.inputsLength > 100 || tx.outputsLength > 2) return false;
            const stripped = tx.unsignedTx;
            if (stripped.length !== data.length || !stripped.every((b,i) => b === data[i])) return false;
        } else if (tx.id !== id || tx.hex !== Array.from(data, b => b.toString(16).padStart(2,'0')).join('')) return false;
        let found = false;
        for (let i = 0; i < tx.outputsLength; i++) {
            const out = tx.getOutput(i);
            if (Array.from(out.script, b => b.toString(16).padStart(2,'0')).join('') !== script) continue;
            if (i !== index || out.amount !== BigInt(sats)) return false;
            found = true;
        }
        return found;
    } catch (_) { return false; }
})()""")

internal actual fun Preauthorization.matchesParent(parent: ByteArray, unsigned: Boolean) = parent.withBytes {
    matchesFunding(Bitcoin.Transaction, it, funding.txid, funding.vout, contract.scriptPubKey, terms.sats.toString(), unsigned)
}

private fun List<String>.triple() = threeValues(this[0], this[1], this[2])

private fun Preauthorization.round(nonces: List<String>): JsAny {
    val tweak = Taproot.tapTweakHash(contract.internalKey.hexToByteArray(), contract.merkleRoot.hexToByteArray())
    return session(Musig.Session, Musig.nonceAggregate(nonces.triple()), keys.triple(),
        bytes(spend.sighash), bytes(tweak.toHexString()))
}

private fun Preauthorization.withNonce(role: Int, seed: ByteArray, action: (JsAny) -> String): String {
    val pair = seed.withBytes {
        generate(Musig.nonceGen, bytes(keys[role]), bytes(contract.outputKey), bytes(spend.sighash), it)
    }
    return try { action(pair) } finally { clear(secret(pair)) }
}

internal actual fun Preauthorization.publicNonce(role: Int, seed: ByteArray) =
    withNonce(role, seed) { exportHex(publicPart(it)) }

internal actual fun Preauthorization.signPart(
    role: Int, seed: ByteArray, key: PrivateKey, nonces: List<String>
) = withNonce(role, seed) { pair ->
    val ctx = round(nonces)
    key.value.withBytes { exportHex(partial(ctx, secret(pair), it)) }
}

private fun verifyRole(ctx: JsAny, sig: JsAny, all: JsAny, role: Int): Boolean =
    js("ctx.partialSigVerify(sig,all,role)")

internal actual fun Preauthorization.verifyPart(role: Int, signature: String, nonces: List<String>) =
    verifyRole(round(nonces), bytes(signature), nonces.triple(), role)

internal actual fun Preauthorization.combine(nonces: List<String>, signatures: List<String>) =
    exportHex(aggregate(round(nonces), signatures.triple()))

private inline fun RegtestEscrow.earlyNonce(role: Int, seed: ByteArray, block: (JsAny) -> String): String {
    val pub = listOf(buyerKey, sellerKey, mediatorKey)[role]
    val pair = seed.withBytes { generate(Musig.nonceGen, bytes(pub), bytes(outputKey), null, it) }
    return try { block(pair) } finally { clear(secret(pair)) }
}

internal actual fun RegtestEscrow.beforeFunding(role: Int, seed: ByteArray) =
    earlyNonce(role, seed) { exportHex(publicPart(it)) }

private fun SellerLastSession.round(pubnonces: List<String>): JsAny {
    val tweak = Taproot.tapTweakHash(contract.internalKey.hexToByteArray(), contract.merkleRoot.hexToByteArray())
    val aggnonce = Musig.nonceAggregate(pubnonces.triple())
    return session(Musig.Session, aggnonce, keys.triple(),
        bytes(spend.sighash), bytes(tweak.toHexString()))
}

internal actual fun SellerLastSession.verifyPartialSig(role: Int, partialSig: String, pubnonces: List<String>) =
    verifyRole(round(pubnonces), bytes(partialSig), pubnonces.triple(), role)

internal actual fun SellerLastSession.aggregatePartialSigs(pubnonces: List<String>, partialSigs: List<String>) =
    exportHex(aggregate(round(pubnonces), partialSigs.triple()))

internal actual fun SellerLastSession.signSaved(
    role: Int, seed: ByteArray, key: PrivateKey, pubnonces: List<String>
) = contract.earlyNonce(role, seed) { pair ->
    val ctx = round(pubnonces)
    key.value.withBytes { exportHex(partial(ctx, secret(pair), it)) }
}

private fun lastSignature(fn: JsAny, key: JsAny, others: JsAny, keys: JsAny, msg: JsAny, tweak: JsAny): JsAny =
    js("fn(key,others,keys,msg,[tweak],[true])")
private fun lastNonce(result: JsAny): JsAny = js("result.publicNonce")
private fun lastPart(result: JsAny): JsAny = js("result.partialSig")

internal actual fun SellerLastSession.signLast(key: PrivateKey, initiatorPubnonce: String, mediatorPubnonce: String): Pair<String, String> {
    val aggothernonce = Musig.nonceAggregate(publicKeys(initiatorPubnonce, mediatorPubnonce))
    val tweak = Taproot.tapTweakHash(contract.internalKey.hexToByteArray(), contract.merkleRoot.hexToByteArray())
    val result = key.value.withBytes {
        lastSignature(Musig.deterministicSign, it, aggothernonce, keys.triple(), bytes(spend.sighash), bytes(tweak.toHexString()))
    }
    return exportHex(lastNonce(result)) to exportHex(lastPart(result))
}
