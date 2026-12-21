package com.localpleb.shared.crypto.nip44

internal const val CHACHA_KEY_BYTES = 32
internal const val CHACHA_NONCE_BYTES = 12

// RFC 8439 section 2.3: constants, key, counter, nonce in a 4x4 word matrix.
private const val ROW = 4
private const val COUNTER = ROW * 3
private const val DOUBLE_ROUNDS = 10
private const val ROTATE_D1 = 16
private const val ROTATE_B1 = 12
private const val ROTATE_D2 = 8
private const val ROTATE_B2 = 7
private val sigma = "expand 32-byte k".encodeToByteArray()

class ChaCha20(
    private val key: ByteArray,
    private val nonce: ByteArray
) {
    private val state = IntArray(ROW * ROW)
    private val stateBytes = ByteArray(state.size * Int.SIZE_BYTES)

    init {
        require(key.size == CHACHA_KEY_BYTES)
        require(nonce.size == CHACHA_NONCE_BYTES)
        loadWords(sigma, 0)
        loadWords(key, ROW)
        loadWords(nonce, COUNTER + 1)
    }

    private fun loadWords(bytes: ByteArray, start: Int) {
        for (i in bytes.indices) {
            val word = start + i / Int.SIZE_BYTES
            val shift = (i % Int.SIZE_BYTES) * Byte.SIZE_BITS
            state[word] = state[word] or (bytes[i].toUByte().toInt() shl shift)
        }
    }

    fun encrypt(data: ByteArray): ByteArray = process(data)
    fun decrypt(data: ByteArray): ByteArray = process(data)

    private fun process(data: ByteArray): ByteArray {
        val result = ByteArray(data.size)
        var offset = 0
        while (offset < data.size) {
            block()
            val blockSize = minOf(stateBytes.size, data.size - offset)
            for (i in 0 until blockSize) {
                result[offset + i] = (data[offset + i].toInt() xor stateBytes[i].toInt()).toByte()
            }
            offset += blockSize
        }
        return result
    }

    private fun block() {
        val x = state.copyOf()
        repeat(DOUBLE_ROUNDS) {
            for (i in 0 until ROW) quarterRound(x, i, ROW + i, 2 * ROW + i, COUNTER + i)
            for (i in 0 until ROW) {
                quarterRound(x, i, ROW + (i + 1) % ROW, 2 * ROW + (i + 2) % ROW, COUNTER + (i + ROW - 1) % ROW)
            }
        }
        for (i in state.indices) {
            val word = x[i] + state[i]
            for (j in 0 until Int.SIZE_BYTES) {
                stateBytes[i * Int.SIZE_BYTES + j] = (word ushr (j * Byte.SIZE_BITS)).toByte()
            }
        }
        state[COUNTER]++
    }

    private fun quarterRound(x: IntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]
        x[d] = (x[d] xor x[a]).rotateLeft(ROTATE_D1)
        x[c] += x[d]
        x[b] = (x[b] xor x[c]).rotateLeft(ROTATE_B1)
        x[a] += x[b]
        x[d] = (x[d] xor x[a]).rotateLeft(ROTATE_D2)
        x[c] += x[d]
        x[b] = (x[b] xor x[c]).rotateLeft(ROTATE_B2)
    }
}
