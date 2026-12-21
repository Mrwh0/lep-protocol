@file:OptIn(ExperimentalUnsignedTypes::class)

package com.localpleb.shared.crypto.secp

import io.eqoty.kryptools.Secp256k1 as EqotySecp256k1
import io.eqoty.kryptools.elliptic.BasePoint
import io.eqoty.kryptools.elliptic.JPoint
import io.eqoty.kryptools.elliptic.ShortCurve
import io.eqoty.kryptools.elliptic.ShortCurvePoint
import io.eqoty.kryptools.elliptic.biginteger.BN

internal const val SCALAR_BYTES = 32
private const val SCALAR_BITS = SCALAR_BYTES * Byte.SIZE_BITS
private const val CURVE_B_COEFFICIENT = 7
private val CURVE_B = BN(CURVE_B_COEFFICIENT)

internal val EC get() = EqotySecp256k1.secp256k1

internal val CURVE_N = BN("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141")
internal val FIELD_P = BN("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F")

internal fun bn(bytes: ByteArray): BN = BN(bytes.toUByteArray())

/** Minimal big-endian bytes of a BN, left-padded to 32. */
internal fun bnToBytes32(n: BN): ByteArray {
    val plain = if (n.red != null) n.fromRed() else n
    val raw = plain.number.toUByteArray().toByteArray()
    return if (raw.size >= SCALAR_BYTES) raw.copyOfRange(raw.size - SCALAR_BYTES, raw.size)
    else ByteArray(SCALAR_BYTES - raw.size) + raw
}

internal fun bitOf(n: BN, i: Int): Int {
    val bytes = bnToBytes32(n)
    return (bytes[bytes.lastIndex - i / Byte.SIZE_BITS].toInt() shr (i % Byte.SIZE_BITS)) and 1
}

/** base^exp mod m — the curve libs' BN has no modPow. */
internal fun modPow(base: BN, exp: BN, mod: BN): BN {
    var result = BN.ONE
    val b = base.mod(mod)
    for (i in SCALAR_BITS - 1 downTo 0) {
        result = result.multiply(result).mod(mod)
        if (bitOf(exp, i) == 1) result = result.multiply(b).mod(mod)
    }
    return result
}

/**
 * Decompresses an x coordinate into a curve point. eqoty's `pointFromX` is an
 * unfinished TODO, so we compute y = sqrt(x³ + 7) directly (secp256k1's p is
 * 3 mod 4, so sqrt = alpha^((p+1)/4)).
 */
internal fun liftX(x: ByteArray, odd: Boolean): ShortCurvePoint {
    val xb = bn(x)
    require(xb < FIELD_P) { "x coordinate out of range" }
    val alpha = xb.multiply(xb).mod(FIELD_P).multiply(xb).add(CURVE_B).mod(FIELD_P)
    var y = modPow(alpha, FIELD_P.add(BN.ONE).shr(2), FIELD_P)
    require(y.multiply(y).mod(FIELD_P) == alpha) { "x coordinate is not on the curve" }
    if (y.isOdd() != odd) y = FIELD_P.subtract(y)
    return (EC.curve as ShortCurve).point(xb, y, null)
}

internal fun gMul(k: BN): ShortCurvePoint {
    val generator = EC.g
    check(generator is ShortCurvePoint) { "Expected an affine secp256k1 generator" }
    return generator.mul(k).affine()
}

/**
 * Scalar multiplication for arbitrary points. eqoty's `BasePoint.mul` is only
 * implemented for the precomputed generator (its endomorphism path delegates to
 * BN.divRound, which is an unfinished TODO for negative inputs), so we do a
 * plain double-and-add in Jacobian coordinates with a single inversion at the
 * end.
 */
internal fun mulPoint(p: ShortCurvePoint, k: BN): ShortCurvePoint {
    var acc = p.curve.jpoint(null, null, null) // point at infinity
    var addend = p.toJ()
    for (i in 0 until SCALAR_BITS) {
        if (bitOf(k, i) == 1) acc = acc.add(addend)
        addend = addend.dblp(1)
    }
    return acc.toP()
}

internal fun BasePoint<ShortCurve>.affine(): ShortCurvePoint = when (this) {
    is ShortCurvePoint -> this
    is JPoint -> this.toP()
}

internal fun BasePoint<ShortCurve>.xOnlyBytes(): ByteArray = bnToBytes32(affine().x!!)

internal fun BasePoint<ShortCurve>.hasEvenY(): Boolean =
    !affine().y!!.let { if (it.red != null) it.fromRed() else it }.isOdd()
