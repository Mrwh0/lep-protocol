@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@file:Suppress("UnusedParameter")

package com.localpleb.shared.data.repository

import kotlin.js.JsAny
import kotlin.js.js

internal fun toJsBytes(input: ByteArray): JsAny = allocate(input.size).also { array ->
    input.forEachIndexed { index, byte -> put(array, index, byte.toInt()) }
}

internal fun fromJsBytes(input: JsAny, size: Int) = ByteArray(size) { get(input, it).toByte() }
private fun allocate(size: Int): JsAny = js("new Uint8Array(size)")
private fun put(array: JsAny, index: Int, byte: Int): Unit = js("{ array[index] = byte; }")
private fun get(array: JsAny, index: Int): Int = js("array[index]")
internal fun wipe(array: JsAny): Unit = js("{ array.fill(0); }")
