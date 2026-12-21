package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.util.Bech32
import com.localpleb.shared.crypto.util.SecureRNG
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.OutPoint
import fr.acinq.bitcoin.PrivateKey
import fr.acinq.bitcoin.Transaction
import fr.acinq.bitcoin.TxId
import fr.acinq.bitcoin.crypto.musig2.IndividualNonce
import fr.acinq.bitcoin.crypto.musig2.Musig2
import fr.acinq.bitcoin.psbt.Psbt
import fr.acinq.bitcoin.utils.Either
import kotlinx.coroutines.sync.Mutex
import kotlin.io.encoding.Base64

private const val NONCE_SEED_BYTES = 32

internal fun OrderRequest.releaseSpend(
    receipt: RegtestReceipt, refund: Boolean = false, mediated: Boolean = false
): RegtestSpend {
    require(receipt.confirmations > 0 && !order.exampleAmount)
    require(order.sats - RELEASE_FEE >= P2TR_DUST)
    val (hrp, words, encoding) = Bech32.decode(destination(refund))
    require(hrp == "bcrt" && encoding == Bech32.Encoding.Bech32m && words.first().toInt() == 1)
    val script = "5120".hexToByteArray() + Bech32.five2eight(words, 1)
    val input = OutPoint(TxId(receipt.txid), receipt.index.toLong())
    val fee = if (mediated) MEDIATION_FEE else RELEASE_FEE
    return RegtestSpend(requireNotNull(agentEscrow), input, order.sats, fee,
        path = refund.leaf().takeIf { mediated }, sellerOutput = script)
}

internal actual fun OrderRequest.buildMediation(coin: RegtestReceipt, refund: Boolean): MediationPlan {
    val spend = releaseSpend(coin, refund, mediated = true)
    return MediationPlan(spend.tx.txid.toString(), Transaction.write(spend.tx).toHexString(), spend.digest.toHex())
}

internal actual fun OrderRequest.buildRelease(
    receipt: RegtestReceipt, revision: Long, refund: Boolean
): ReleaseProposal {
    require(revision > 0)
    val spend = releaseSpend(receipt, refund)
    return ReleaseProposal(
        rumor.id, revision, receipt.txid, receipt.index, order.sats, RELEASE_FEE, order.sats - RELEASE_FEE,
        destination(refund), spend.tx.txid.toString(),
        Transaction.write(spend.tx).toHexString(), spend.digest.toHex(),
        Base64.encode(Psbt.write(spend.unsignedPsbt()).toByteArray())
    )
}

/** Rebuild from local terms, not the coordinator's destination, amount, or transaction. */
internal fun OrderRequest.verifyRelease(current: OrderUpdate, proposal: ReleaseProposal): RegtestSpend {
    require(current.phase == EscrowPhase.RELEASE_REQUESTED)
    current.quote.validate(rumor.id, order.sats, requireNotNull(agentEscrow))
    val state = requireNotNull(current.state)
    state.validate(this, current)
    require(state.requestedBy == members.first() && state.error == null)
    val receipt = requireNotNull(current.receipt)
    require(proposal == releaseProposal(receipt, current.revision))
    return releaseSpend(receipt)
}

/** In-memory participant round. Discard on cancellation or restart; never serialize secret nonces. */
internal class ReleaseRound(
    order: OrderRequest,
    current: OrderUpdate,
    private val approved: ReleaseProposal,
    identity: com.localpleb.shared.crypto.secp.PrivateKey
) {
    private val plan = order.verifyRelease(current, approved)
    private val signer = PrivateKey(order.cooperativeKey(identity).value)
    private val nonces = Musig2.generateNonce(
        ByteVector32(SecureRNG.nextBytes(NONCE_SEED_BYTES)), Either.Left(signer), plan.keys, plan.digest, null
    )
    val publicNonce = nonces.second
    private val singleUse = Mutex()

    fun sign(order: OrderRequest, current: OrderUpdate, buyer: IndividualNonce, seller: IndividualNonce): ByteVector32 {
        // Deliberately never unlock, including when verification fails or callbacks race.
        check(singleUse.tryLock())
        order.verifyRelease(current, approved)
        require(if (plan.keys.first() == signer.publicKey()) buyer == publicNonce else seller == publicNonce)
        return checkNotNull(plan.session(buyer, seller).sign(nonces.first, signer).right)
    }
}
