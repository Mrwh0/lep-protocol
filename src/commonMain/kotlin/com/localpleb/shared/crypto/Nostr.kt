package com.localpleb.shared.crypto

import com.localpleb.shared.crypto.util.Bech32
import com.localpleb.shared.crypto.util.toHex

/** Nostr key info for the app/UI layer. */
data class NostrKeyInfo(
    val privHex: String,
    val nsec: String,
    val npub: String,
    val pubKeyHex: String,
)

/** Public-facing account info — no private key material, safe for UI layers. */
data class PublicAccountInfo(
    val npub: String,
    val pubKeyHex: String,
)

/** Generate a new random Nostr keypair (privHex, nsec, npub). */
fun generateNostrKeyInfo(): NostrKeyInfo {
    val (priv, _) = generateRandomKeyPair()
    return nostrKeyInfoFromPrivateKey(priv)
}

/** Import a Nostr keypair from hex (privHex, nsec, npub). */
fun importNostrKeyInfoFromHex(hex: String): NostrKeyInfo =
    nostrKeyInfoFromPrivateKey(com.localpleb.shared.crypto.secp.PrivateKey(
        com.localpleb.shared.crypto.util.hexToBytes(hex)))

/**
 * Import a Nostr private key from nsec (bech32) and return the hex string.
 * Throws if the nsec is invalid or does not decode to a valid secret key.
 */
fun importNostrPrivHexFromNsec(nsec: String): String {
    val privHex = decodeBech32("nsec", nsec).toHex()
    require(validateSecretKey(privHex)) { "Invalid secret key" }
    return privHex
}

private fun nostrKeyInfoFromPrivateKey(priv: com.localpleb.shared.crypto.secp.PrivateKey): NostrKeyInfo {
    val xonly = priv.xOnlyPublicKey()
    return NostrKeyInfo(
        privHex = priv.value.toHex(),
        nsec = encodeBech32("nsec", priv.value),
        npub = encodeBech32("npub", xonly.value),
        pubKeyHex = xonly.value.toHex(),
    )
}

/**
 * Creates a SecureSigner from a private key hex string. The signing lambda closes
 * over the private key without exposing it, so the signer is safe to pass to
 * other modules. Returns null if the key is invalid.
 */
fun createSecureSignerFromHex(privHex: String): SecureSigner? =
    try {
        val (privateKey, _) = importKeyPairFromHex(privHex)
        val pubKeyHex = privateKey.xOnlyPublicKey().value.toHex()
        SecureSigner(pubKeyHex) { hashToSign -> signHashSchnorr(hashToSign, privateKey) }
    } catch (_: IllegalArgumentException) {
        null
    }

/**
 * Encodes a 32-byte Nostr key (private or public) to bech32 with the given HRP (e.g., "nsec" or "npub").
 */
fun encodeNostrBech32(hrp: String, key: ByteArray): String =
    Bech32.encode(hrp, Bech32.eight2five(key), Bech32.Encoding.Bech32)

/** Generic bech32 encoder for any byte array and HRP. */
fun encodeBech32(hrp: String, data: ByteArray): String =
    Bech32.encode(hrp, Bech32.eight2five(data), Bech32.Encoding.Bech32)

/**
 * Decodes a bech32-encoded Nostr key (e.g., nsec, npub) and returns the raw bytes.
 * Throws if the bech32 string is invalid or the HRP does not match.
 */
fun decodeBech32(hrp: String, bech32: String): ByteArray {
    val (decodedHrp, words, _) = Bech32.decode(bech32)
    require(decodedHrp == hrp) { "Expected HRP '$hrp' but got '$decodedHrp'" }
    return Bech32.five2eight(words, 0)
}
