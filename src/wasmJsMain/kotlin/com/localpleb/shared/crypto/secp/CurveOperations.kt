@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.localpleb.shared.crypto.secp

import com.localpleb.shared.data.repository.fromJsBytes
import com.localpleb.shared.data.repository.toJsBytes
import com.localpleb.shared.data.repository.wipe
import kotlin.js.JsAny

private inline fun ByteArray.withBytes(action: (JsAny) -> ByteArray): ByteArray {
    val bytes = toJsBytes(this)
    return try { action(bytes) } finally { wipe(bytes) }
}

internal actual fun signBip340(digest: ByteArray, secret: ByteArray, aux: ByteArray): ByteArray =
    secret.withBytes { key ->
        aux.withBytes { random ->
            fromJsBytes(NobleSchnorr.sign(toJsBytes(digest), key, random), SCALAR_BYTES * 2)
        }
    }

internal actual fun compressedKey(secret: ByteArray): ByteArray =
    secret.withBytes { fromJsBytes(NobleCurve.getPublicKey(it, true), SCALAR_BYTES + 1) }

internal actual fun addPublicTweak(compressed: ByteArray, tweak: ByteArray): ByteArray {
    val points = NobleCurve.ProjectivePoint
    val key = points.fromHex(toJsBytes(compressed))
    // A zero tweak is valid, but zero is not a valid input to getPublicKey.
    val result = if (tweak.all { it == 0.toByte() }) key
    else key.add(points.fromHex(NobleCurve.getPublicKey(toJsBytes(tweak), true)))
    return fromJsBytes(result.toRawBytes(true), SCALAR_BYTES + 1)
}

internal actual fun sharedX(secret: ByteArray, peer: ByteArray): ByteArray = secret.withBytes {
    val point = NobleCurve.getSharedSecret(it, toJsBytes(peer), true)
    try {
        val compressed = fromJsBytes(point, SCALAR_BYTES + 1)
        try { compressed.copyOfRange(1, compressed.size) } finally { compressed.fill(0) }
    } finally {
        wipe(point)
    }
}
