package com.localpleb.shared.crypto.nip44

import com.localpleb.shared.crypto.importPublicKeyFromXOnlyHex
import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.secp.PublicKey
import com.localpleb.shared.crypto.secp.sharedX
import com.localpleb.shared.crypto.util.Base64
import com.localpleb.shared.crypto.util.hmacSha256
import com.localpleb.shared.crypto.util.SecureRNG
import kotlin.math.floor
import kotlin.math.log2

private const val HASH_BYTES = 32
private const val MAC_KEY_OFFSET = CHACHA_KEY_BYTES + CHACHA_NONCE_BYTES
private const val MESSAGE_KEY_BYTES = MAC_KEY_OFFSET + HASH_BYTES

private object Nip44Padding {
    private const val MIN_CHUNK = 32
    private const val CHUNKS_PER_POWER = 8

    fun calcPaddedLen(len: Int): Int {
        check(len > 0) { "expected positive integer" }
        if (len <= MIN_CHUNK) return MIN_CHUNK
        val nextPower = 1 shl (floor(log2(len - 1f)) + 1).toInt()
        val chunk = maxOf(MIN_CHUNK, nextPower / CHUNKS_PER_POWER)
        return chunk * ((len - 1) / chunk + 1)
    }

    fun pad(plaintext: String): ByteArray {
        val bytes = plaintext.encodeToByteArray()
        check(bytes.size in 1..UShort.MAX_VALUE.toInt()) { "Invalid plaintext length: ${bytes.size}" }
        val padded = ByteArray(2 + calcPaddedLen(bytes.size))
        padded[0] = (bytes.size ushr Byte.SIZE_BITS).toByte()
        padded[1] = bytes.size.toByte()
        return bytes.copyInto(padded, destinationOffset = 2)
    }

    fun unpad(padded: ByteArray): String {
        check(padded.size >= 2) { "Missing length prefix" }
        val size = (padded[0].toUByte().toInt() shl Byte.SIZE_BITS) or padded[1].toUByte().toInt()
        check(padded.size == 2 + calcPaddedLen(size)) { "Invalid padding" }
        return padded.decodeToString(2, 2 + size)
    }
}

class Nip44v2 {
    private val hkdf = Hkdf()
    private val saltPrefix = "nip44-v2".encodeToByteArray()

    fun encrypt(
        plaintext: String,
        conversationKey: ByteArray,
    ): EncryptedInfo {
        val nonce = SecureRNG.nextBytes(HASH_BYTES)
        return encryptWithNonce(plaintext, conversationKey, nonce)
    }

    fun encryptWithNonce(
        plaintext: String,
        conversationKey: ByteArray,
        nonce: ByteArray,
    ): EncryptedInfo {
        val messageKeys = getMessageKeys(conversationKey, nonce)
        val padded = Nip44Padding.pad(plaintext)
        val ciphertext = ChaCha20(messageKeys.chachaKey, messageKeys.chachaNonce).encrypt(padded)
        val mac = messageKeys.mac(ciphertext, nonce)
        return EncryptedInfo(
            nonce = nonce,
            ciphertext = ciphertext,
            mac = mac,
        )
    }

    fun decrypt(
        payload: String,
        conversationKey: ByteArray,
    ): EncryptedInfo {
        val decoded = EncryptedInfo.decodePayload(payload)
        return decrypt(decoded, conversationKey)
    }

    fun decrypt(
        decoded: EncryptedInfo,
        conversationKey: ByteArray,
    ): EncryptedInfo {
        val messageKey = getMessageKeys(conversationKey, decoded.nonce)
        val calculatedMac = messageKey.mac(decoded.ciphertext, decoded.nonce)
        check(calculatedMac.contentEquals(decoded.mac)) {
            "Invalid Mac: Calculated ..."
        }
        // KMP compatible ChaCha20 decryption
        val padded = ChaCha20(messageKey.chachaKey, messageKey.chachaNonce).encrypt(decoded.ciphertext)
        return EncryptedInfo(
            nonce = decoded.nonce,
            ciphertext = padded,
            mac = decoded.mac,
        )
    }

    fun calcPaddedLen(len: Int): Int = Nip44Padding.calcPaddedLen(len)

    fun unpad(padded: ByteArray): String = Nip44Padding.unpad(padded)

    fun getMessageKeys(
        conversationKey: ByteArray,
        nonce: ByteArray,
    ): MessageKey {
        val keys = hkdf.expand(conversationKey, nonce, MESSAGE_KEY_BYTES)
        return MessageKey(
            chachaKey = keys.copyOfRange(0, CHACHA_KEY_BYTES),
            chachaNonce = keys.copyOfRange(CHACHA_KEY_BYTES, MAC_KEY_OFFSET),
            hmacKey = keys.copyOfRange(MAC_KEY_OFFSET, MESSAGE_KEY_BYTES),
        )
    }

    class MessageKey(
        val chachaKey: ByteArray,
        val chachaNonce: ByteArray,
        val hmacKey: ByteArray,
    ) {
        internal fun mac(message: ByteArray, aad: ByteArray): ByteArray {
            check(aad.size == HASH_BYTES) { "AAD must be 32 bytes" }
            return hmacSha256(hmacKey, aad + message)
        }
    }

    fun computeConversationKey(privateKey: PrivateKey, publicKey: PublicKey): ByteArray {
        val secret = sharedX(privateKey.value, publicKey.value)
        return try { hkdf.extract(secret, saltPrefix) } finally { secret.fill(0) }
    }

    fun computeConversationKey(privateKey: ByteArray, publicKeyHex: String): ByteArray =
        computeConversationKey(PrivateKey(privateKey), importPublicKeyFromXOnlyHex(publicKeyHex))

    class EncryptedInfo(
        val nonce: ByteArray,
        val ciphertext: ByteArray,
        val mac: ByteArray,
    ) {
        companion object {
            const val V: Int = 2
            private const val CIPHERTEXT_START = 1 + HASH_BYTES
            private const val MIN_ENCODED = 132
            private const val MAX_ENCODED = 87472
            private const val MIN_DECODED = 99
            private const val MAX_DECODED = 65603

            fun decodePayload(payload: String): EncryptedInfo {
                check(payload.length in MIN_ENCODED..MAX_ENCODED) {
                    "Invalid payload length ${payload.length}"
                }
                check(payload[0] != '#') { "Unknown encryption version ${payload[0]}" }

                val bytes = try {
                    Base64.decodeBytes(payload)
                } catch (e: IllegalArgumentException) {
                    throw IllegalStateException("Invalid NIP-44v2 base64 payload", e)
                }
                check(bytes.size in MIN_DECODED..MAX_DECODED) { "Invalid decoded payload length" }
                check(bytes[0].toInt() == V) { "Unsupported NIP-44 version" }
                val macStart = bytes.size - HASH_BYTES
                return EncryptedInfo(
                    nonce = bytes.copyOfRange(1, CIPHERTEXT_START),
                    ciphertext = bytes.copyOfRange(CIPHERTEXT_START, macStart),
                    mac = bytes.copyOfRange(macStart, bytes.size),
                )
            }
        }

        fun encodePayload(): String =
            Base64.encode(byteArrayOf(V.toByte()) + nonce + ciphertext + mac)
    }

    /**
     * Helper to encrypt a string payload with a conversation key and return the encoded payload.
     */
    fun encryptPayload(payload: String, conversationKey: ByteArray): String {
        val encrypted = encrypt(payload, conversationKey)
        return encrypted.encodePayload()
    }
}

fun Nip44v2.encrypt(
    msg: String,
    privateKey: ByteArray,
    pubKey: ByteArray,
): Nip44v2.EncryptedInfo = encrypt(msg, computeConversationKey(
    PrivateKey(privateKey),
    PublicKey(pubKey)
))

fun Nip44v2.decrypt(
    payload: String,
    privateKey: ByteArray,
    pubKey: ByteArray,
): Nip44v2.EncryptedInfo = decrypt(payload, computeConversationKey(
    PrivateKey(privateKey),
    PublicKey(pubKey)
))
