@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@file:JsModule("@scure/btc-signer/musig2")

package com.localpleb.shared.escrow

import kotlin.js.JsAny
import kotlin.js.JsModule

internal external fun keyAggregate(publicKeys: JsAny): JsAny
internal external fun keyAggExport(context: JsAny): JsAny
