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
    val ProjectivePoint: NoblePointFactory
    fun getPublicKey(secret: JsAny, compressed: Boolean): JsAny
    fun getSharedSecret(secret: JsAny, peer: JsAny, compressed: Boolean): JsAny
}

internal external interface NoblePointFactory : JsAny {
    fun fromHex(bytes: JsAny): NoblePoint
}

internal external interface NoblePoint : JsAny {
    fun add(other: NoblePoint): NoblePoint
    fun toRawBytes(compressed: Boolean): JsAny
}
