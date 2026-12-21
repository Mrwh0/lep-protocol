package com.localpleb.shared.crypto.util

import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
object Base64 {
    fun encode(input: ByteArray): String = kotlin.io.encoding.Base64.encode(input)
    fun decodeBytes(input: String): ByteArray = kotlin.io.encoding.Base64.decode(input)
}
