package com.localpleb.shared.crypto

/**
 * A secure interface for signing.
 *
 * Holds the public key and a signing lambda that produces a signature for a
 * given 32-byte hash, without exposing the private key. Safe to pass to
 * other modules/UI layers.
 */
class SecureSigner(
    val pubKeyHex: String,
    val signer: (hashToSign: ByteArray) -> ByteArray,
)
