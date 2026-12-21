@file:OptIn(ExperimentalUnsignedTypes::class)

package com.localpleb.shared.crypto.secp

import com.localpleb.shared.crypto.util.XOnlyHexKey
import com.localpleb.shared.crypto.util.hexToBytes
import io.eqoty.kryptools.elliptic.ShortCurvePoint
import io.eqoty.kryptools.elliptic.biginteger.BN

private const val COMPRESSED_BYTES = 1 + SCALAR_BYTES
private const val UNCOMPRESSED_BYTES = 1 + 2 * SCALAR_BYTES

internal expect fun compressedKey(secret: ByteArray): ByteArray
internal expect fun sharedX(secret: ByteArray, peer: ByteArray): ByteArray

/** A 32-byte secp256k1 private key (scalar in [1, n-1]). */
class PrivateKey(val value: ByteArray) {
    init {
        require(value.size == SCALAR_BYTES) { "private key must be 32 bytes" }
        val d = bn(value)
        require(d > BN.ZERO && d < CURVE_N) { "private key out of range" }
    }

    internal fun scalar(): BN = bn(value)

    internal fun point(): ShortCurvePoint = gMul(scalar())

    fun publicKey(): PublicKey = PublicKey(compressedKey(value))

    fun xOnlyPublicKey(): XonlyPublicKey = XonlyPublicKey(compressedKey(value).copyOfRange(1, COMPRESSED_BYTES))
}

/** A compressed (33-byte) or uncompressed (65-byte) secp256k1 public key. */
class PublicKey(val value: ByteArray) {
    init {
        require(value.size == COMPRESSED_BYTES || value.size == UNCOMPRESSED_BYTES) {
            "public key must be 33 or 65 bytes"
        }
    }

    internal fun point(): ShortCurvePoint =
        if (value.size == COMPRESSED_BYTES) liftX(value.copyOfRange(1, COMPRESSED_BYTES), value[0] == 0x03.toByte())
        else EC.curve.decodePoint(value.toUByteArray(), null) as ShortCurvePoint

    fun xOnly(): XonlyPublicKey = XonlyPublicKey(point().xOnlyBytes())

    operator fun times(priv: PrivateKey): PublicKey =
        PublicKey(mulPoint(point(), priv.scalar()).encode(true).toByteArray())
}

/** A 32-byte x-only (BIP-340) public key. */
class XonlyPublicKey(val value: ByteArray) {
    init {
        require(value.size == SCALAR_BYTES) { "x-only public key must be 32 bytes" }
    }

    /** Lifts x into the even-Y curve point, or throws if x is not on the curve. */
    internal fun point(): ShortCurvePoint = liftX(value, false)

    fun validate() {
        point()
    }
}

fun XOnlyHexKey.toPublicKey(): PublicKey = PublicKey(byteArrayOf(0x02) + hexToBytes(this))
