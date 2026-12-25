package com.localpleb.shared.bitcoin

import com.localpleb.shared.crypto.Taproot
import com.localpleb.shared.crypto.secp.XonlyPublicKey
import com.localpleb.shared.crypto.util.Bech32

const val MAX_MONEY = 2_100_000_000_000_000L
const val DEFAULT_P2TR_DUST = 330L
const val P2TR_OUTPUT_VBYTES = 43L

/** Expects an already tweaked output key, not a Taproot internal key. */
fun BitcoinNetwork.outputAddress(key: ByteArray): String {
    XonlyPublicKey(key).validate()
    return Taproot.encodeSegwitAddress(hrp, 1, key)
}

/** Validates encoding only. Networks sharing a prefix still require a genesis check. */
fun BitcoinNetwork.taprootScript(address: String): ByteArray {
    val (prefix, words, encoding) = Bech32.decode(address)
    require(prefix == hrp && encoding == Bech32.Encoding.Bech32m && words.first().toInt() == 1)
    val key = Bech32.five2eight(words, 1)
    require(key.size == 32 && outputAddress(key) == address)
    return byteArrayOf(0x51, 0x20) + key
}

/** SIGHASH_DEFAULT, 64-byte signatures, no annex, single-byte CompactSize counts. */
fun keyPathVbytes(inputs: Int, outputs: Int): Long {
    require(inputs in 1..252 && outputs in 1..252)
    val weight = 42L + inputs * 230L + outputs * P2TR_OUTPUT_VBYTES * 4
    return (weight + 3) / 4
}
