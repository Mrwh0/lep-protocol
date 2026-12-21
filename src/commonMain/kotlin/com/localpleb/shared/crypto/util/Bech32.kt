package com.localpleb.shared.crypto.util

/**
 * Bech32 (BIP-173) — pure Kotlin port of the reference implementation,
 * matching the fr.acinq.bitcoin.Bech32 API surface used by the original codebase.
 */
object Bech32 {
    private const val WORD_BITS = 5
    private const val WORD_MASK = (1 shl WORD_BITS) - 1
    private const val BYTE_MASK = 0xffL
    private const val CHECKSUM_WORDS = 6
    private const val CHECKSUM_SHIFT = WORD_BITS * (CHECKSUM_WORDS - 1)
    private const val CHECKSUM_MASK = (1 shl CHECKSUM_SHIFT) - 1
    private const val BECH32M_CONST = 0x2bc830a3
    private const val ASCII_SIZE = 128
    private const val MIN_LENGTH = CHECKSUM_WORDS + 2
    private const val MAX_LENGTH = 90
    private const val MAX_HRP_LENGTH = MAX_LENGTH - CHECKSUM_WORDS - 1
    private val printableAscii = '!'..'~'

    // BIP-173 generator polynomial coefficients, in bit order.
    private const val GEN0 = 0x3b6a57b2
    private const val GEN1 = 0x26508e6d
    private const val GEN2 = 0x1ea119fa
    private const val GEN3 = 0x3d4233dd
    private const val GEN4 = 0x2a1462b3
    private val generators = intArrayOf(GEN0, GEN1, GEN2, GEN3, GEN4)

    enum class Encoding { Bech32, Bech32m }

    const val ALPHABET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val codes = IntArray(ASCII_SIZE) { -1 }.apply {
        ALPHABET.forEachIndexed { i, c -> this[c.code] = i }
    }

    private fun polymod(values: IntArray): Int {
        var chk = 1
        for (v in values) {
            val top = chk ushr CHECKSUM_SHIFT
            chk = (chk and CHECKSUM_MASK shl WORD_BITS) xor v
            for (i in generators.indices) {
                chk = chk xor if (((top ushr i) and 1) != 0) generators[i] else 0
            }
        }
        return chk
    }

    private fun hrpExpand(hrp: String): IntArray {
        val result = IntArray(hrp.length * 2 + 1)
        for (i in hrp.indices) result[i] = hrp[i].code ushr WORD_BITS
        result[hrp.length] = 0
        for (i in hrp.indices) result[hrp.length + 1 + i] = hrp[i].code and WORD_MASK
        return result
    }

    private fun verifyChecksum(hrp: String, data: IntArray): Encoding {
        val exp = hrpExpand(hrp)
        val values = IntArray(exp.size + data.size)
        exp.copyInto(values)
        data.copyInto(values, exp.size)
        return when (polymod(values)) {
            1 -> Encoding.Bech32
            BECH32M_CONST -> Encoding.Bech32m
            else -> throw IllegalArgumentException("invalid checksum for $hrp")
        }
    }

    private fun createChecksum(hrp: String, data: IntArray, encoding: Encoding): IntArray {
        val exp = hrpExpand(hrp)
        val enc = if (encoding == Encoding.Bech32) 1 else BECH32M_CONST
        val values = IntArray(exp.size + data.size + CHECKSUM_WORDS)
        exp.copyInto(values)
        data.copyInto(values, exp.size)
        val mod = polymod(values) xor enc
        return IntArray(CHECKSUM_WORDS) { (mod ushr (WORD_BITS * (CHECKSUM_WORDS - 1 - it))) and WORD_MASK }
    }

    /** @param data int5-encoded data */
    fun encode(hrp: String, data: ByteArray, encoding: Encoding): String {
        require(hrp.length >= 1) { "hrp $hrp must have at least one character" }
        require(hrp.all { it in printableAscii }) { "invalid characters in hrp $hrp" }
        val checksum = createChecksum(hrp.lowercase(), data.map { it.toInt() }.toIntArray(), encoding)
        val chars = (data.map { it.toInt() } + checksum.toList())
            .map { ALPHABET[it] }.joinToString("")
        return hrp + "1" + chars
    }

    /** @return (hrp, int5 data, encoding) */
    fun decode(bech32: String, noLimit: Boolean = false): Triple<String, ByteArray, Encoding> {
        require(bech32 == bech32.lowercase() || bech32 == bech32.uppercase()) {
            "bech32 cannot mix upper and lower case"
        }
        require(bech32.length in MIN_LENGTH..MAX_LENGTH || noLimit) {
            "bech32 string length ${bech32.length} out of bounds"
        }
        val input = bech32.lowercase()
        val pos = input.lastIndexOf('1')
        require(pos > 0 && input.length - pos > CHECKSUM_WORDS) { "invalid bech32 separator or checksum" }
        val hrp = input.substring(0, pos)
        require(hrp.length in 1..MAX_HRP_LENGTH) { "hrp must contain 1 to 83 characters" }
        val data = input.substring(pos + 1).map { c ->
            require(c.code < ASCII_SIZE) { "invalid bech32 character $c" }
            val d = codes[c.code]
            require(d != -1) { "invalid bech32 character $c" }
            d
        }.toIntArray()
        val encoding = verifyChecksum(hrp, data)
        return Triple(hrp, data.copyOfRange(0, data.size - CHECKSUM_WORDS).map { it.toByte() }.toByteArray(), encoding)
    }

    /** @return (hrp, int8 data, encoding) */
    fun decodeBytes(bech32: String, noLimit: Boolean = false): Triple<String, ByteArray, Encoding> {
        val (hrp, int5s, encoding) = decode(bech32, noLimit)
        return Triple(hrp, five2eight(int5s, 0), encoding)
    }

    /** Converts an array of uint8 into an array of uint5 */
    fun eight2five(input: ByteArray): ByteArray {
        val output = mutableListOf<Int>()
        var buffer = 0L
        var count = 0
        input.forEach { b ->
            buffer = (buffer shl Byte.SIZE_BITS) or (b.toLong() and BYTE_MASK)
            count += Byte.SIZE_BITS
            while (count >= WORD_BITS) {
                output.add(((buffer shr (count - WORD_BITS)) and WORD_MASK.toLong()).toInt())
                count -= WORD_BITS
            }
        }
        if (count > 0) output.add(((buffer shl (WORD_BITS - count)) and WORD_MASK.toLong()).toInt())
        return output.map { it.toByte() }.toByteArray()
    }

    /** Converts an array of uint5 into an array of uint8 */
    fun five2eight(input: ByteArray, offset: Int): ByteArray {
        var buffer = 0L
        var count = 0
        val output = mutableListOf<Int>()
        for (i in offset until input.size) {
            buffer = (buffer shl WORD_BITS) or (input[i].toLong() and WORD_MASK.toLong())
            count += WORD_BITS
            while (count >= Byte.SIZE_BITS) {
                output.add(((buffer shr (count - Byte.SIZE_BITS)) and BYTE_MASK).toInt())
                count -= Byte.SIZE_BITS
            }
        }
        require(count < WORD_BITS) { "invalid input data count=$count" }
        require((buffer and ((1L shl count) - 1)) == 0L) { "non-zero padding" }
        return output.map { it.toByte() }.toByteArray()
    }
}
