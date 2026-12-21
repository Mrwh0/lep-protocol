package com.localpleb.shared.crypto.nip44

import com.localpleb.shared.crypto.util.HmacSha256

class Hkdf(
    val hashLen: Int = 32,
) {
    fun extract(
        key: ByteArray,
        salt: ByteArray,
    ): ByteArray {
        // In HKDF-Extract, the salt is the key for HMAC, and the IKM (key) is the data.
        return HmacSha256(salt).mac(key)
    }

    fun expand(
        key: ByteArray,
        nonce: ByteArray,
        outputLength: Int,
    ): ByteArray {
        check(key.size == hashLen)
        check(nonce.size == hashLen)

        val n = (outputLength + hashLen - 1) / hashLen // Ceiling division
        val mac = HmacSha256(key)
        var hashRound = ByteArray(0)
        val generatedBytes = ByteArray(n * hashLen)
        var offset = 0

        for (roundNum in 1..n) {
            val input = hashRound + nonce + roundNum.toByte()
            hashRound = mac.mac(input)
            hashRound.copyInto(generatedBytes, offset)
            offset += hashLen
        }

        return generatedBytes.copyOfRange(0, outputLength)
    }
}
