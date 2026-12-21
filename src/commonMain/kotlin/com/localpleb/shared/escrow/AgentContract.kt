package com.localpleb.shared.escrow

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

data class AgentAddresses(val escrow: String, val payout: String, val refund: String) {
    // Compatibility for existing regtest diagnostics.
    val seller get() = payout
    val buyer get() = refund
}

private fun orderTweak(reference: String, purpose: String): ByteArray {
    require(hexKey.matches(reference))
    val context = "regtest\u0000".encodeToByteArray() + reference.hexToByteArray()
    val hash = taggedHash("LocalPleb/AgentEscrow/v1", context + purpose.encodeToByteArray())
    require(hash.any { it != 0.toByte() })
    return hash
}

private fun destination(reference: String, member: String, purpose: String): String {
    val tweak = internalScalarOf(orderTweak(reference, purpose))
    val (key, _) = tweakedPoint(XonlyPublicKey(member.hexToByteArray()), tweak)
    return Taproot.p2trAddress(key, network = Taproot.Network.REGTEST)
}

internal fun RegtestEscrow.addresses(reference: String, members: List<String>) = AgentAddresses(
    escrow = address,
    payout = destination(reference, members[1], SELLER_PAYOUT),
    refund = destination(reference, members[0], BUYER_REFUND)
)

/** Local recipient only. The returned key already includes the final Taproot tweak. */
internal fun OrderRequest.recoverDestinationKey(identity: PrivateKey): PrivateKey {
    val owner = identity.xOnlyPublicKey().value.toHexString()
    require(agentAddresses != null && owner in members.take(2))
    return SettlementKey(rumor.id, keyReference, owner == initiator).recover(identity)
}

fun SettlementKey.address(owner: String) =
    destination(reference, owner, if (refund) BUYER_REFUND else SELLER_PAYOUT)

fun SettlementKey.recover(identity: PrivateKey): PrivateKey {
    val expected = address(identity.xOnlyPublicKey().value.toHexString())
    val child = tweakedPrivateKey(identity, orderTweak(reference, if (refund) BUYER_REFUND else SELLER_PAYOUT))
    val key = Taproot.tweakPrivateKey(child)
    check(Taproot.encodeSegwitAddress(Taproot.Network.REGTEST.hrp, 1, key.xOnlyPublicKey().value) == expected)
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
    val child = tweakedPrivateKey(identity, orderTweak(keyReference, role))
    check(child.publicKey().value.toHexString() == expected)
    return child
}

internal fun OrderRequest.mediationKey(identity: PrivateKey): PrivateKey {
    require(precommitted && identity.xOnlyPublicKey().value.toHexString() == mediator)
    val child = tweakedPrivateKey(identity, orderTweak(keyReference, "operator"))
    check(child.publicKey().value.toHexString() == requireNotNull(agentEscrow).mediatorKey)
    return child
}

/** Frozen derivation labels, indexed by initiator, counterparty, mediator. Never rename the hash inputs. */
internal fun agentContract(reference: String, members: List<String>): RegtestEscrow {
    val roles = listOf("buyer", "seller", "operator")
    require(hexKey.matches(reference) && members.size == roles.size)
    require(members.distinct().size == roles.size && members.all(hexKey::matches))
    val keys = members.zip(roles) { member, role ->
        val hash = orderTweak(reference, role)
        val (x, odd) = tweakedPoint(XonlyPublicKey(member.hexToByteArray()), internalScalarOf(hash))
        // BIP-327 needs the full point, not just the x-only tapscript key.
        (if (odd) "03" else "02") + x.toHexString()
    }
    return RegtestEscrow(keys[0], keys[1], keys[2], DEMO_DELAY)
}
