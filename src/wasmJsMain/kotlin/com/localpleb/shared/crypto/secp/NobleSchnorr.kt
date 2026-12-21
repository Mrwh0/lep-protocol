@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@file:JsModule("@noble/curves/secp256k1")

package com.localpleb.shared.crypto.secp

import kotlin.js.JsModule
import kotlin.js.JsName
import kotlin.js.JsAny

@JsName("schnorr")
internal external object NobleSchnorr {
    @Suppress("UnusedParameter")
    fun sign(message: JsAny, secret: JsAny, aux: JsAny): JsAny
    @Suppress("UnusedParameter") // Consumed by the external JS implementation.
    fun verify(signature: String, digest: String, publicKey: String): Boolean
}

@JsName("secp256k1")
@Suppress("UnusedParameter")
internal external object NobleCurve {
    fun getPublicKey(secret: JsAny, compressed: Boolean): JsAny
    fun getSharedSecret(secret: JsAny, peer: JsAny, compressed: Boolean): JsAny
}
