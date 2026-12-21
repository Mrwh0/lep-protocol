package com.localpleb.shared.crypto.util

import org.kotlincrypto.hash.sha2.SHA256

/**
 * HMAC-SHA256 (RFC 2104). The key pads are absorbed once at construction and
 * each [mac] call clones the pre-seeded digest states, so the 64-byte pad
 * blocks are never re-hashed — worthwhile in HKDF expand, which calls mac()
 * several times with the same key.
 */
class HmacSha256(key: ByteArray) {
    private companion object {
        const val BLOCK_BYTES = 64
        const val INNER_PAD = 0x36
        const val OUTER_PAD = 0x5c
    }

    private val inner: SHA256 = SHA256()
    private val outer: SHA256 = SHA256()

    init {
        val keyPadded = (if (key.size > BLOCK_BYTES) sha256(key) else key).copyOf(BLOCK_BYTES)
        inner.update(ByteArray(BLOCK_BYTES) { (keyPadded[it].toInt() xor INNER_PAD).toByte() })
        outer.update(ByteArray(BLOCK_BYTES) { (keyPadded[it].toInt() xor OUTER_PAD).toByte() })
    }

    fun mac(data: ByteArray): ByteArray =
        outer.copy().digest(inner.copy().digest(data))
}

fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray = HmacSha256(key).mac(data)
