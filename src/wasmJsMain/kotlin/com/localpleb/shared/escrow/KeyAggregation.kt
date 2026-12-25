@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@file:Suppress("UnusedParameter") // Referenced inside js() expressions.

package com.localpleb.shared.escrow

import kotlin.js.JsAny
import kotlin.js.js

// This aggregation bridge handles public keys only.
internal actual fun aggregateEscrowKeys(buyer: String, seller: String): String =
    exportHex(keyAggExport(keyAggregate(publicKeys(buyer, seller))))

internal fun publicKeys(buyer: String, seller: String): JsAny =
    js("[buyer, seller].map(h => Uint8Array.from(h.match(/../g), b => parseInt(b, 16)))")

internal fun threeValues(a: String, b: String, c: String): JsAny =
    js("[a,b,c].map(h => Uint8Array.from(h.match(/../g), v => parseInt(v, 16)))")

internal actual fun aggregateThreeKeys(buyer: String, seller: String, mediator: String): String =
    exportHex(keyAggExport(keyAggregate(threeValues(buyer, seller, mediator))))

internal fun exportHex(key: JsAny): String =
    js("Array.from(key, b => b.toString(16).padStart(2, '0')).join('')")
