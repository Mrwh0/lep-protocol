package com.localpleb.shared.crypto.util

import dev.whyoleg.cryptography.random.CryptographyRandom

object SecureRNG {
    fun nextBytes(size: Int): ByteArray = CryptographyRandom.nextBytes(size)

    fun nextLong(): Long {
        val bytes = nextBytes(Long.SIZE_BYTES)
        var value = 0L
        for (byte in bytes) value = (value shl Byte.SIZE_BITS) or byte.toUByte().toLong()
        return value
    }
}
