package com.localpleb.shared.escrow

import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.OutPoint
import fr.acinq.bitcoin.SigHash
import fr.acinq.bitcoin.Transaction
import fr.acinq.bitcoin.TxId

internal actual fun OrderRequest.traderSpend(receipt: RegtestReceipt, refund: Boolean): TraderSpend {
    val fees = traderFees(refund)
    val contract = requireNotNull(agentEscrow)
    val plan = RegtestSpend(contract, OutPoint(TxId(receipt.txid), receipt.index.toLong()), order.sats,
        fees.mining, sellerOutput = destination(refund).p2trScript(network), service = fees.service)
    val tx = if (asyncV6) plan.tx.copy(txIn = listOf(plan.tx.txIn.single().copy(sequence = V6_RECOVERY_BLOCKS.toLong())))
        else plan.tx
    val digest = tx.hashForSigningTaprootScriptPath(0, plan.inputs, SigHash.SIGHASH_DEFAULT,
        ByteVector32(requireNotNull(contract.cooperativeHash)))
    return TraderSpend(tx.txid.toString(), Transaction.write(tx).toHexString(), digest.toHex())
}
