package com.localpleb.shared.crypto

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.secp.PublicKey
import com.localpleb.shared.crypto.secp.SCALAR_BYTES
import com.localpleb.shared.crypto.secp.XonlyPublicKey
import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.crypto.util.hexToBytes
import com.localpleb.shared.crypto.util.toHex

/**
 * Generates a new random valid secp256k1 key pair.
 * @return Pair of PrivateKey and PublicKey
 */
fun generateRandomKeyPair(): Pair<PrivateKey, PublicKey> {
    while (true) {
        val candidate = SecureRNG.nextBytes(SCALAR_BYTES)
        try {
            val priv = PrivateKey(candidate)
            return Pair(priv, priv.publicKey())
        } catch (_: IllegalArgumentException) {
            // Invalid key, try again
        }
    }
}

fun generateRandomKeyPairBytes(): Pair<ByteArray, ByteArray> {
    val (priv, pub) = generateRandomKeyPair()
    return Pair(priv.value, pub.value)
}

/**
 * Imports a private key from a hex string and returns the PrivateKey and PublicKey.
 * Throws if the key is invalid.
 */
fun importKeyPairFromHex(hex: String): Pair<PrivateKey, PublicKey> {
    val priv = PrivateKey(hexToBytes(hex))
    return Pair(priv, priv.publicKey())
}

/** Returns the x-only public key from a PrivateKey. */
fun getXOnlyKeyFromPrivateKey(priv: PrivateKey): XonlyPublicKey = priv.xOnlyPublicKey()

/** Validates if a hex string is a valid secp256k1 private key. */
fun validateSecretKey(hex: String): Boolean =
    try {
        PrivateKey(hexToBytes(hex))
        true
    } catch (_: IllegalArgumentException) {
        false
    }

/**
 * Imports a compressed public key from an x-only public key hex string (32 bytes).
 * Prepends '02' to create a valid compressed public key (33 bytes), i.e. assumes
 * the even-Y representative — the convention required by the NIP-44 spec.
 */
fun importPublicKeyFromXOnlyHex(xOnlyHex: String): PublicKey {
    require(xOnlyHex.length == 2 * SCALAR_BYTES) { "X-only public key hex must be 64 characters (32 bytes)" }
    return PublicKey(byteArrayOf(0x02) + hexToBytes(xOnlyHex))
}

// Data class to safely expose key data to the app/UI layer
data class NostrKeyPair(
    val privHex: String,
    val pubHex: String,
    val xOnlyPubHex: String,
)

fun generateNostrKeyPairForUi(): NostrKeyPair {
    val (priv, pub) = generateRandomKeyPair()
    return NostrKeyPair(priv.value.toHex(), pub.value.toHex(), priv.xOnlyPublicKey().value.toHex())
}

fun importNostrKeyPairForUi(hex: String): NostrKeyPair {
    val (priv, pub) = importKeyPairFromHex(hex)
    return NostrKeyPair(priv.value.toHex(), pub.value.toHex(), priv.xOnlyPublicKey().value.toHex())
}
