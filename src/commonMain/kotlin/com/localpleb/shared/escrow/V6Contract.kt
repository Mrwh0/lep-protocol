package com.localpleb.shared.escrow

import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class V6Leaf(val path: String, val csv: Int, val script: String, val hash: String, val controlBlock: String)

/** Public Regtest recovery material. Ordered keys are initiator, counterparty, mediator. */
@Serializable
data class V6Contract(
    val version: Int, val network: String, val order: String, val terms: PreauthorizedEscrow,
    val keys: List<String>, val internalKey: String, val merkleRoot: String, val outputKey: String,
    val oddParity: Boolean, val address: String, val scriptPubKey: String, val leaves: List<V6Leaf>,
    val payout: String, val refund: String, val feeAddress: String?, val serviceSat: Long
)

fun PreauthorizedEscrow.recoveryContract(): V6Contract {
    val tree = contract()
    val reference = id
    fun dispute(name: String, path: Fallback) = V6Leaf(name, tree.disputeBlocks, tree.script(path),
        tree.leafHash(path), tree.controlBlock(path))
    return V6Contract(6, "regtest", reference, this, listOf(tree.buyerKey, tree.sellerKey, tree.mediatorKey),
        tree.internalKey, tree.merkleRoot, tree.outputKey, tree.oddParity, tree.address, tree.scriptPubKey,
        listOf(dispute("refund", Fallback.BUYER_MEDIATED), dispute("payout", Fallback.SELLER_MEDIATED),
            V6Leaf("traders", V6_RECOVERY_BLOCKS, checkNotNull(tree.cooperativeScript),
                checkNotNull(tree.cooperativeHash), checkNotNull(tree.cooperativeControlBlock))),
        SettlementKey(reference, reference, false).address(counterparty),
        SettlementKey(reference, reference, true).address(initiator), service()?.address, serviceSat)
}

fun PreauthorizedEscrow.contractMessage() = message(mediator, "contract", Json.encodeToString(recoveryContract()))

/** The caller authenticates the NIP-17 seal. Never use received scripts to build the expected tree. */
fun PreauthorizedEscrow.verifyContract(rumor: NostrEnvelope): V6Contract {
    val expected = recoveryContract()
    checkMessage(rumor, mediator, "contract", Json.encodeToString(expected))
    return expected
}
