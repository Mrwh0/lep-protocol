package com.localpleb.shared.crypto.secp

import com.localpleb.shared.crypto.util.toHex

internal actual fun verifyBip340(signature: ByteArray, digest: ByteArray, publicKey: ByteArray): Boolean =
    NobleSchnorr.verify(signature.toHex(), digest.toHex(), publicKey.toHex())
