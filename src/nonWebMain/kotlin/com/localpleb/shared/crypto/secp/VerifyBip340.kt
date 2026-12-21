package com.localpleb.shared.crypto.secp

import fr.acinq.secp256k1.Secp256k1
import fr.acinq.secp256k1.Secp256k1Exception

internal actual fun verifyBip340(signature: ByteArray, digest: ByteArray, publicKey: ByteArray): Boolean =
    try {
        Secp256k1.verifySchnorr(signature, digest, publicKey)
    } catch (_: Secp256k1Exception) {
        // A 32-byte relay key can still fail native x-only point parsing.
        false
    }
