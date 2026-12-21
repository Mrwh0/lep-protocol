package com.localpleb.shared.crypto.util

fun hexToBytes(hex: String): ByteArray = hex.hexToByteArray()

fun ByteArray.toHex(): String = toHexString()

typealias HexKey = String
typealias XOnlyHexKey = String
