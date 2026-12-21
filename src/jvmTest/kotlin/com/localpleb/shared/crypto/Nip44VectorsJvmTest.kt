package com.localpleb.shared.crypto

import com.localpleb.shared.crypto.nip44.Nip44v2
import com.localpleb.shared.crypto.util.hexToBytes
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.crypto.util.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.fail

/**
 * Runs the official NIP-44 test vectors (nip44.vectors.json) — valid AND
 * invalid. Consolidated port of the original project's 8 per-category JVM
 * test files.
 */
class Nip44VectorsJvmTest {

    private val nip44 = Nip44v2()
    private val errors = mutableListOf<String>()

    private val root by lazy {
        val text = javaClass.getResource("/nip44.vectors.json")!!.readText()
        Json.parseToJsonElement(text).jsonObject["v2"]!!.jsonObject
    }
    private val valid get() = root["valid"]!!.jsonObject
    private val invalid get() = root["invalid"]!!.jsonObject

    private fun run(name: String, block: () -> Unit) {
        errors.clear()
        try {
            block()
        } catch (e: Exception) {
            fail("$name threw: ${e.message}\n" + errors.joinToString("\n"))
        }
        if (errors.isNotEmpty()) fail("$name failures:\n" + errors.joinToString("\n"))
    }

    @Test
    fun conversationKeys() = run("get_conversation_key") {
        for ((i, v) in valid["get_conversation_key"]!!.jsonArray.withIndex()) {
            val sec1 = v.jsonObject["sec1"]!!.jsonPrimitive.content
            val pub2 = v.jsonObject["pub2"]!!.jsonPrimitive.content
            val expected = v.jsonObject["conversation_key"]!!.jsonPrimitive.content
            try {
                val got = nip44.computeConversationKey(hexToBytes(sec1), pub2).toHex()
                if (got != expected) errors.add("vec $i: expected $expected got $got")
            } catch (e: Exception) {
                errors.add("vec $i threw: ${e.message}")
            }
        }
    }

    @Test
    fun messageKeys() = run("get_message_keys") {
        val obj = valid["get_message_keys"]!!.jsonObject
        val convKey = hexToBytes(obj["conversation_key"]!!.jsonPrimitive.content)
        for ((i, k) in obj["keys"]!!.jsonArray.withIndex()) {
            val nonce = hexToBytes(k.jsonObject["nonce"]!!.jsonPrimitive.content)
            val keys = nip44.getMessageKeys(convKey, nonce)
            if (keys.chachaKey.toHex() != k.jsonObject["chacha_key"]!!.jsonPrimitive.content)
                errors.add("vec $i chacha_key mismatch")
            if (keys.chachaNonce.toHex() != k.jsonObject["chacha_nonce"]!!.jsonPrimitive.content)
                errors.add("vec $i chacha_nonce mismatch")
            if (keys.hmacKey.toHex() != k.jsonObject["hmac_key"]!!.jsonPrimitive.content)
                errors.add("vec $i hmac_key mismatch")
        }
    }

    @Test
    fun paddedLen() = run("calc_padded_len") {
        for ((i, pair) in valid["calc_padded_len"]!!.jsonArray.withIndex()) {
            val len = pair.jsonArray[0].jsonPrimitive.content.toInt()
            val expected = pair.jsonArray[1].jsonPrimitive.content.toInt()
            val got = nip44.calcPaddedLen(len)
            if (got != expected) errors.add("vec $i: len=$len expected $expected got $got")
        }
    }

    @Test
    fun encryptDecrypt() = run("encrypt_decrypt") {
        for ((i, v) in valid["encrypt_decrypt"]!!.jsonArray.withIndex()) {
            val convKey = hexToBytes(v.jsonObject["conversation_key"]!!.jsonPrimitive.content)
            val nonce = hexToBytes(v.jsonObject["nonce"]!!.jsonPrimitive.content)
            val plaintext = v.jsonObject["plaintext"]!!.jsonPrimitive.content
            val expectedPayload = v.jsonObject["payload"]!!.jsonPrimitive.content
            try {
                val payload = nip44.encryptWithNonce(plaintext, convKey, nonce).encodePayload()
                if (payload != expectedPayload) errors.add("vec $i payload mismatch")
                val decrypted = nip44.unpad(nip44.decrypt(expectedPayload, convKey).ciphertext)
                if (decrypted != plaintext) errors.add("vec $i decrypted != plaintext")
            } catch (e: Exception) {
                errors.add("vec $i threw: ${e.message}")
            }
        }
    }

    @Test
    fun encryptDecryptLongMsg() = run("encrypt_decrypt_long_msg") {
        for ((i, v) in valid["encrypt_decrypt_long_msg"]!!.jsonArray.withIndex()) {
            val convKey = hexToBytes(v.jsonObject["conversation_key"]!!.jsonPrimitive.content)
            val nonce = hexToBytes(v.jsonObject["nonce"]!!.jsonPrimitive.content)
            val pattern = v.jsonObject["pattern"]!!.jsonPrimitive.content
            val repeat = v.jsonObject["repeat"]!!.jsonPrimitive.content.toInt()
            val expectedPlainSha = v.jsonObject["plaintext_sha256"]!!.jsonPrimitive.content
            val expectedPayloadSha = v.jsonObject["payload_sha256"]!!.jsonPrimitive.content
            try {
                val plaintext = pattern.repeat(repeat)
                if (sha256(plaintext.encodeToByteArray()).toHex() != expectedPlainSha)
                    errors.add("vec $i plaintext sha mismatch")
                val payload = nip44.encryptWithNonce(plaintext, convKey, nonce).encodePayload()
                if (sha256(payload.encodeToByteArray()).toHex() != expectedPayloadSha)
                    errors.add("vec $i payload sha mismatch")
                val decrypted = nip44.unpad(nip44.decrypt(payload, convKey).ciphertext)
                if (decrypted != plaintext) errors.add("vec $i decrypted != plaintext")
            } catch (e: Exception) {
                errors.add("vec $i threw: ${e.message}")
            }
        }
    }

    @Test
    fun invalidConversationKeys() = run("invalid.get_conversation_key") {
        for ((i, v) in invalid["get_conversation_key"]!!.jsonArray.withIndex()) {
            val sec1 = v.jsonObject["sec1"]!!.jsonPrimitive.content
            val pub2 = v.jsonObject["pub2"]!!.jsonPrimitive.content
            val note = v.jsonObject["note"]?.jsonPrimitive?.content ?: ""
            try {
                nip44.computeConversationKey(hexToBytes(sec1), pub2)
                errors.add("vec $i ($note): did not throw")
            } catch (e: Exception) {
                // expected
            }
        }
    }

    @Test
    fun invalidDecrypt() = run("invalid.decrypt") {
        for ((i, v) in invalid["decrypt"]!!.jsonArray.withIndex()) {
            val convKey = hexToBytes(v.jsonObject["conversation_key"]!!.jsonPrimitive.content)
            val payload = v.jsonObject["payload"]!!.jsonPrimitive.content
            try {
                nip44.unpad(nip44.decrypt(payload, convKey).ciphertext)
                errors.add("vec $i: did not throw for invalid payload")
            } catch (e: Exception) {
                // expected
            }
        }
    }

    @Test
    fun invalidEncryptMsgLengths() = run("invalid.encrypt_msg_lengths") {
        for ((i, len) in invalid["encrypt_msg_lengths"]!!.jsonArray.withIndex()) {
            val size = len.jsonPrimitive.content.toInt()
            try {
                nip44.encryptWithNonce("a".repeat(size), ByteArray(32), ByteArray(32))
                errors.add("vec $i: did not throw for msg length $size")
            } catch (e: Exception) {
                // expected
            }
        }
    }
}
