package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.PublicKey
import fr.acinq.bitcoin.crypto.musig2.IndividualNonce
import fr.acinq.bitcoin.crypto.musig2.Musig2
import fr.acinq.bitcoin.utils.Either
import kotlinx.coroutines.sync.Mutex
import fr.acinq.bitcoin.PrivateKey as BitcoinKey

internal actual fun OrderRequest.aggregateRelease(
    coin: RegtestReceipt,
    plan: ReleaseProposal,
    fulfillment: SigningPacket,
    partial: String
): String {
    val spend = releaseSpend(coin, fulfillment.refund)
    val nonces = listOf(requireNotNull(fulfillment.buyerNonce), fulfillment.publicNonce).map { IndividualNonce(it) }
    val signatures = listOf(ByteVector32(partial), ByteVector32(requireNotNull(fulfillment.partialSignature)))
    val tx = spend.settle(nonces, signatures)
    require(tx.txid.toString() == plan.txid)
    return tx.txIn.single().witness.stack.single().toHex()
}

internal actual fun initialNonce(contract: RegtestEscrow, seed: ByteArray): String {
    val keys = listOf(PublicKey.fromHex(contract.buyerKey), PublicKey.fromHex(contract.sellerKey))
    return Musig2.generateNonce(ByteVector32(seed), Either.Right(keys.first()), keys, null, null)
        .second.toByteArray().toHexString()
}

internal actual fun localNonce(
    order: OrderRequest,
    receipt: RegtestReceipt,
    seller: Boolean,
    seed: ByteArray,
    refund: Boolean
): LocalNonce {
    val spend = order.releaseSpend(receipt, refund)
    val publicKey = if (seller) spend.keys.last() else spend.keys.first()
    val message = if (order.precommitted && !seller) null else spend.digest
    val pair = Musig2.generateNonce(ByteVector32(seed), Either.Right(publicKey), spend.keys, message, null)
    return object : LocalNonce {
        private val burned = Mutex()
        override val publicNonce = pair.second.toByteArray().toHexString()
        override fun discard() { burned.tryLock() }
        override fun sign(key: PrivateKey, buyer: String, seller: String): String {
            check(burned.tryLock())
            val signer = BitcoinKey(key.value)
            require(signer.publicKey() == publicKey)
            require(publicNonce == if (publicKey == spend.keys.first()) buyer else seller)
            val session = spend.session(IndividualNonce(buyer), IndividualNonce(seller))
            return checkNotNull(session.sign(pair.first, signer).right).toHex()
        }
    }
}

internal actual fun verifySellerPartial(order: OrderRequest, receipt: RegtestReceipt, packet: SigningPacket): Boolean {
    val spend = order.releaseSpend(receipt, packet.refund)
    val seller = IndividualNonce(packet.publicNonce)
    val session = spend.session(IndividualNonce(requireNotNull(packet.buyerNonce)), seller)
    return session.verify(ByteVector32(requireNotNull(packet.partialSignature)), seller, spend.keys.last())
}
