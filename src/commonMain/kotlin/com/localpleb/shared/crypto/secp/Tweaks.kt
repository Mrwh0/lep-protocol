package com.localpleb.shared.crypto.secp

import io.eqoty.kryptools.elliptic.biginteger.BN

/** Scalar from 32 bytes, validated < n (used by taproot tweaks). */
internal fun internalScalarOf(bytes: ByteArray): BN {
    val s = bn(bytes)
    require(s < CURVE_N) { "scalar out of range" }
    return s
}

/** Q = P + t·G for taproot key tweaking. Returns (x-only bytes, oddY). */
internal fun tweakedPoint(internalPubKey: XonlyPublicKey, tweak: BN): Pair<ByteArray, Boolean> {
    val q = internalPubKey.point().toJ().add(gMul(tweak).toJ()).toP()
    return q.xOnlyBytes() to !q.hasEvenY()
}

/** Tweaked private key: parity-normalized d + tweak mod n. */
internal fun tweakedPrivateKey(priv: PrivateKey, tweakHash: ByteArray): PrivateKey {
    val d0 = priv.scalar()
    val p = priv.point()
    val d = if (p.hasEvenY()) d0 else CURVE_N.subtract(d0)
    val tweak = internalScalarOf(tweakHash)
    return PrivateKey(bnToBytes32(d.add(tweak).mod(CURVE_N)))
}
