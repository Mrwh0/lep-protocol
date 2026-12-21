package com.localpleb.shared.crypto.util

import org.kotlincrypto.hash.sha2.SHA256

fun sha256(data: ByteArray): ByteArray = SHA256().digest(data)

/** BIP-340 tagged hash: SHA256(SHA256(tag) || SHA256(tag) || msg). */
internal fun taggedHash(tag: String, msg: ByteArray): ByteArray {
    val tagHash = sha256(tag.encodeToByteArray())
    return sha256(tagHash + tagHash + msg)
}
