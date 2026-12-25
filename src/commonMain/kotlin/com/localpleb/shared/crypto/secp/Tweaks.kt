package com.localpleb.shared.crypto.secp

import io.eqoty.kryptools.elliptic.biginteger.BN

/** Scalar from 32 bytes, validated < n (used by taproot tweaks). */
internal fun internalScalarOf(bytes: ByteArray): BN {
    val s = bn(bytes)
    require(s < CURVE_N) { "scalar out of range" }
    return s
}

internal expect fun addPublicTweak(compressed: ByteArray, tweak: ByteArray): ByteArray

/** Q = P + t·G for taproot key tweaking. Returns (x-only bytes, oddY). */
internal fun tweakedPoint(internalPubKey: XonlyPublicKey, tweak: BN): Pair<ByteArray, Boolean> {
    // BIP-340 always lifts the internal key to even Y. Keep the output parity for BIP-327.
    val q = addPublicTweak(byteArrayOf(2) + internalPubKey.value, bnToBytes32(tweak))
    require(q.size == SCALAR_BYTES + 1 && q[0].toInt() in 2..3)
    return q.copyOfRange(1, q.size) to (q[0].toInt() == 3)
}

/** Tweaked private key: parity-normalized d + tweak mod n. */
internal fun tweakedPrivateKey(priv: PrivateKey, tweakHash: ByteArray): PrivateKey {
    val d0 = priv.scalar()
    val d = if (priv.publicKey().value[0].toInt() == 2) d0 else CURVE_N.subtract(d0)
    val tweak = internalScalarOf(tweakHash)
    return PrivateKey(bnToBytes32(d.add(tweak).mod(CURVE_N)))
}
