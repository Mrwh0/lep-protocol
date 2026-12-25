package com.localpleb.shared.escrow

import com.localpleb.shared.bitcoin.outputAddress
import com.localpleb.shared.crypto.Taproot
import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.secp.XonlyPublicKey
import com.localpleb.shared.crypto.secp.internalScalarOf
import com.localpleb.shared.crypto.secp.tweakedPoint
import com.localpleb.shared.crypto.secp.tweakedPrivateKey
import com.localpleb.shared.crypto.util.taggedHash

private val hexKey = Regex("[0-9a-f]{64}")
private const val SELLER_PAYOUT = "seller-payout"
private const val BUYER_REFUND = "buyer-refund"
private const val MEDIATOR_FEE = "operator-fee"

data class AgentAddresses(val escrow: String, val payout: String, val refund: String) {
    // Compatibility for existing regtest diagnostics.
    val seller get() = payout
    val buyer get() = refund
}

internal fun orderTweak(
    reference: String, purpose: String, network: BitcoinNetwork = BitcoinNetwork.REGTEST
): ByteArray {
    require(hexKey.matches(reference))
    val context = "${network.domain}\u0000".encodeToByteArray() + reference.hexToByteArray()
    val hash = taggedHash("LocalPleb/AgentEscrow/v1", context + purpose.encodeToByteArray())
    require(hash.any { it != 0.toByte() })
    return hash
}

private fun destination(
    reference: String, member: String, purpose: String, network: BitcoinNetwork = BitcoinNetwork.REGTEST
): String {
    val tweak = internalScalarOf(orderTweak(reference, purpose, network))
    val (key, _) = tweakedPoint(XonlyPublicKey(member.hexToByteArray()), tweak)
    return network.outputAddress(Taproot.tweakPublicKey(XonlyPublicKey(key)).first.value)
}

internal fun RegtestEscrow.addresses(reference: String, members: List<String>) = AgentAddresses(
    escrow = address,
    payout = destination(reference, members[1], SELLER_PAYOUT, network),
    refund = destination(reference, members[0], BUYER_REFUND, network)
)

internal fun OrderRequest.feeAddress() = destination(keyReference, mediator, MEDIATOR_FEE, network)

/** Separate from the dispute signing key. Recover only from the authenticated order. */
fun OrderRequest.recoverFeeKey(identity: PrivateKey): PrivateKey {
    require(identity.xOnlyPublicKey().value.toHexString() == mediator)
    return feeReference().recover(identity)
}

fun OrderRequest.feeReference(): SettlementKey {
    val output = requireNotNull(mediatorOutput)
    val record = SettlementKey(rumor.id, keyReference, refund = false, mediatorFee = true, network = network)
    check(record.address(mediator) == output.address)
    return record
}

/** Local recipient only. The returned key already includes the final Taproot tweak. */
internal fun OrderRequest.recoverDestinationKey(identity: PrivateKey): PrivateKey {
    val owner = identity.xOnlyPublicKey().value.toHexString()
    require(agentAddresses != null && owner in members.take(2))
    return SettlementKey(rumor.id, keyReference, owner == initiator, network = network).recover(identity)
}

private val SettlementKey.purpose get() = when {
    mediatorFee -> MEDIATOR_FEE
    refund -> BUYER_REFUND
    else -> SELLER_PAYOUT
}

fun SettlementKey.address(owner: String) = destination(reference, owner, purpose, network)

fun SettlementKey.recover(identity: PrivateKey): PrivateKey {
    network.requireSigning()
    val expected = address(identity.xOnlyPublicKey().value.toHexString())
    val child = tweakedPrivateKey(identity, orderTweak(reference, purpose, network))
    val key = try { Taproot.tweakPrivateKey(child) } finally { child.value.fill(0) }
    check(network.outputAddress(key.xOnlyPublicKey().value) == expected)
    return key
}

/** Cooperative input keys are distinct from the single-recipient payout keys. */
internal fun OrderRequest.cooperativeKey(identity: PrivateKey): PrivateKey {
    val contract = requireNotNull(agentEscrow)
    val (role, expected) = when (identity.xOnlyPublicKey().value.toHexString()) {
        initiator -> "buyer" to contract.buyerKey
        counterparty -> "seller" to contract.sellerKey
        else -> error("Only the initiator and counterparty can sign the cooperative path")
    }
    network.requireSigning()
    val child = tweakedPrivateKey(identity, orderTweak(keyReference, role, network))
    check(child.publicKey().value.toHexString() == expected)
    return child
}

internal fun OrderRequest.mediationKey(identity: PrivateKey): PrivateKey {
    require(precommitted && identity.xOnlyPublicKey().value.toHexString() == mediator)
    network.requireSigning()
    val child = tweakedPrivateKey(identity, orderTweak(keyReference, "operator", network))
    check(child.publicKey().value.toHexString() == requireNotNull(agentEscrow).mediatorKey)
    return child
}

/** Frozen derivation labels, indexed by initiator, counterparty, mediator. Never rename the hash inputs. */
internal fun agentContract(
    reference: String, members: List<String>, network: BitcoinNetwork = BitcoinNetwork.REGTEST,
    threeLeaf: Boolean = false, preauthorized: Boolean = false
): RegtestEscrow {
    val roles = listOf("buyer", "seller", "operator")
    require(hexKey.matches(reference) && members.size == roles.size)
    require(members.distinct().size == roles.size && members.all(hexKey::matches))
    val keys = members.zip(roles) { member, role ->
        val hash = orderTweak(reference, role, network)
        val (x, odd) = tweakedPoint(XonlyPublicKey(member.hexToByteArray()), internalScalarOf(hash))
        // BIP-327 needs the full point, not just the x-only tapscript key.
        (if (odd) "03" else "02") + x.toHexString()
    }
    return RegtestEscrow(keys[0], keys[1], keys[2], DEMO_DELAY, network, threeLeaf, preauthorized)
}
