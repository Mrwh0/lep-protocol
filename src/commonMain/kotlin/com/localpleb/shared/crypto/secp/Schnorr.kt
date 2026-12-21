package com.localpleb.shared.crypto.secp

internal expect fun signBip340(digest: ByteArray, secret: ByteArray, aux: ByteArray): ByteArray
internal expect fun verifyBip340(signature: ByteArray, digest: ByteArray, publicKey: ByteArray): Boolean

object Schnorr {
    private const val SIGNATURE_BYTES = 2 * SCALAR_BYTES

    /**
     * BIP-340 sign. [msg] must be a 32-byte hash. [aux] is 32 bytes of
     * auxiliary randomness (default zeros, matching acinq's NoTweak usage).
     */
    fun sign(msg: ByteArray, priv: PrivateKey, aux: ByteArray = ByteArray(SCALAR_BYTES)): ByteArray {
        require(msg.size == SCALAR_BYTES) { "msg must be 32 bytes" }
        require(aux.size == SCALAR_BYTES) { "aux must be 32 bytes" }

        return signBip340(msg, priv.value, aux)
    }

    /** BIP-340 verify. [msg] is the 32-byte hash, [sig] the 64-byte signature. */
    fun verify(msg: ByteArray, sig: ByteArray, pubKey: XonlyPublicKey): Boolean {
        if (msg.size != SCALAR_BYTES || sig.size != SIGNATURE_BYTES) return false
        return verifyBip340(sig, msg, pubKey.value)
    }
}
