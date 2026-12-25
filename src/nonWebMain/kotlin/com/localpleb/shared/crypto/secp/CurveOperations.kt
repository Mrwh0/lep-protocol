package com.localpleb.shared.crypto.secp

import fr.acinq.secp256k1.Secp256k1

internal actual fun signBip340(digest: ByteArray, secret: ByteArray, aux: ByteArray): ByteArray =
    Secp256k1.signSchnorr(digest, secret, aux)

internal actual fun compressedKey(secret: ByteArray): ByteArray =
    Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(secret))

internal actual fun addPublicTweak(compressed: ByteArray, tweak: ByteArray): ByteArray =
    Secp256k1.pubKeyCompress(Secp256k1.pubKeyTweakAdd(Secp256k1.pubkeyParse(compressed), tweak))

internal actual fun sharedX(secret: ByteArray, peer: ByteArray): ByteArray {
    // NIP-44 requires the raw X coordinate, not libsecp's hashed ECDH result.
    val point = Secp256k1.pubKeyTweakMul(Secp256k1.pubkeyParse(peer), secret)
    return try { point.copyOfRange(1, 1 + SCALAR_BYTES) } finally { point.fill(0) }
}
