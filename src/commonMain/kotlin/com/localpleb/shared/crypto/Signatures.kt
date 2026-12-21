package com.localpleb.shared.crypto

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.secp.Schnorr
import com.localpleb.shared.crypto.secp.XonlyPublicKey
import com.localpleb.shared.crypto.util.sha256

/**
 * Signs an arbitrary string message using Schnorr signature (BIP-340).
 * Hashes the message first, then signs the hash.
 * @return the 64-byte signature
 */
fun signStringSchnorr(message: String, privateKey: PrivateKey): ByteArray =
    Schnorr.sign(sha256(message.encodeToByteArray()), privateKey)

/**
 * Signs a 32-byte hash using Schnorr signature (BIP-340).
 * Use this for signing Nostr events, where the event ID is the hash.
 * @return the 64-byte signature
 */
fun signHashSchnorr(hash: ByteArray, privateKey: PrivateKey): ByteArray =
    Schnorr.sign(hash, privateKey)

fun signHashSchnorr(hash: ByteArray, privateKey: ByteArray): ByteArray =
    Schnorr.sign(hash, PrivateKey(privateKey))

/** Verifies a Schnorr signature for an arbitrary string message. */
fun verifyStringSignatureSchnorr(
    message: String,
    signature: ByteArray,
    xonlyPublicKey: XonlyPublicKey,
): Boolean = Schnorr.verify(sha256(message.encodeToByteArray()), signature, xonlyPublicKey)

/**
 * Verifies a Schnorr signature for a 32-byte hash.
 * Use this for verifying Nostr events.
 */
fun verifyHashSignatureSchnorr(
    hash: ByteArray,
    signature: ByteArray,
    xonlyPublicKey: XonlyPublicKey,
): Boolean = Schnorr.verify(hash, signature, xonlyPublicKey)

/** Verifies a Schnorr signature using a raw 32-byte x-only public key. */
fun verifyHashSignatureSchnorr(hash: ByteArray, signature: ByteArray, pubkey: ByteArray): Boolean =
    try {
        Schnorr.verify(hash, signature, XonlyPublicKey(pubkey))
    } catch (_: IllegalArgumentException) {
        false
    }
